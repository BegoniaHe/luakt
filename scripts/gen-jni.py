#!/usr/bin/env python3
"""Regenerate the JNI glue of Lua55Natives from its Java source.

This is the jnigen-compatible code generator for `luakt`: the C/C++ bodies live
in the `/*JNI ... */` class block and in the `/* ... */` comment trailing each
`native` method of `Lua55Natives.java`.  The generated files are

    luakt/src/main/cpp/generated/Lua55Natives.cpp
    luakt/src/main/cpp/generated/Lua55Natives.h

Usage:

    python scripts/gen-jni.py            # regenerate in place
    python scripts/gen-jni.py --check    # exit 1 if the checked-in files are stale

The `.h` file is produced with `javac -h` (the modern replacement of `javah`
used by the original jnigen), so a JDK must be on `PATH` or `JAVA_HOME`.
"""

import argparse
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
JAVA_DIR = ROOT / "luakt/src/main/java"
NATIVES_CLASS = "io.github.begoniahe.luakt.Lua55Natives"
JAVA_FILE = JAVA_DIR / "io/github/begoniahe/luakt/Lua55Natives.java"
OUT_DIR = ROOT / "luakt/src/main/cpp/generated"

PRIMITIVES = {
    "void": "void",
    "boolean": "jboolean",
    "byte": "jbyte",
    "char": "jchar",
    "short": "jshort",
    "int": "jint",
    "long": "jlong",
    "float": "jfloat",
    "double": "jdouble",
}

# Java reference types that jnigen converts on the C side (and therefore
# prefixes with `obj_`), mapped to their JNI type and C type.
CONVERTED = {
    "String": ("jstring", "char*"),
    "Buffer": ("jobject", "unsigned char*"),
    "ByteBuffer": ("jobject", "char*"),
    "CharBuffer": ("jobject", "unsigned short*"),
    "ShortBuffer": ("jobject", "short*"),
    "IntBuffer": ("jobject", "int*"),
    "LongBuffer": ("jobject", "long long*"),
    "FloatBuffer": ("jobject", "float*"),
    "DoubleBuffer": ("jobject", "double*"),
}

OBJECTS = {
    "Object": "jobject",
    "Class": "jclass",
}

MODIFIERS = r"(?:(?:public|private|protected|static|final|synchronized)\s+)*"
NATIVE_RE = re.compile(
    r"^[ \t]*(?P<mods>" + MODIFIERS + r")native\s+(?P<mods2>" + MODIFIERS + r")"
    r"(?P<ret>[\w.$]+(?:\[\])?)\s+(?P<name>\w+)\s*\((?P<args>[^)]*)\)\s*"
    r"(?:throws\s+[\w.,\s]+)?;\s*/\*(?P<body>.*?)\*/",
    re.M | re.S,
)
SECTION_RE = re.compile(r"/\*JNI(?P<code>.*?)\*/", re.S)


class Type:
    def __init__(self, java_type):
        self.java = java_type
        if java_type in PRIMITIVES:
            self.jni = PRIMITIVES[java_type]
            self.c = None
        elif java_type in CONVERTED:
            self.jni, self.c = CONVERTED[java_type]
        elif java_type in OBJECTS:
            self.jni = OBJECTS[java_type]
            self.c = None
        elif java_type.endswith("[]"):
            self.jni = "jobjectArray"
            self.c = None
        else:
            self.jni = "jobject"
            self.c = None

    @property
    def converted(self):
        return self.c is not None


class Argument:
    def __init__(self, java_type, name):
        self.type = Type(java_type)
        self.name = name

    @property
    def jni_name(self):
        return "obj_" + self.name if self.type.converted else self.name


class Native:
    def __init__(self, is_static, ret, name, args, body, line):
        self.is_static = is_static
        self.ret = Type(ret)
        self.name = name
        self.args = args
        self.body = body
        self.line = line

    @property
    def jni_name(self):
        return "Java_" + NATIVES_CLASS.replace(".", "_") + "_" + self.name.replace("_", "_1")

    @property
    def auto_args(self):
        """Arguments the generator converts itself.

        A converted argument referenced as `obj_<name>` in the body is prepared
        by the body itself (jnigen's manual mode, e.g. nullable strings).
        """
        return [a for a in self.args if a.type.converted and not re.search(rf"\bobj_{a.name}\b", self.body)]


class Section:
    def __init__(self, code, line):
        self.code = code
        self.line = line


def parse_args(text):
    args = []
    for part in text.split(","):
        part = part.strip()
        if not part:
            continue
        java_type, name = part.rsplit(None, 1)
        args.append(Argument(java_type.strip(), name.strip()))
    return args


def line_of(text, index):
    return text.count("\n", 0, index) + 1


def parse(java):
    segments = [
        (
            m.start(),
            Native(
                is_static="static" in (m.group("mods") + m.group("mods2")).split(),
                ret=m.group("ret"),
                name=m.group("name"),
                args=parse_args(m.group("args")),
                body=m.group("body").replace("\r", ""),
                line=line_of(java, m.start()) + 1,
            ),
        )
        for m in NATIVE_RE.finditer(java)
    ]
    segments.extend(
        (
            m.start(),
            Section(m.group("code").replace("\r", ""), line_of(java, m.start()) + 1),
        )
        for m in SECTION_RE.finditer(java)
    )
    segments.sort(key=lambda s: s[0])
    return [segment for _, segment in segments]


def body_block(native):
    return f"\n//@line:{native.line}\n{native.body}\n"


def signature(head, native, extra_args=None):
    self_arg = "jclass clazz" if native.is_static else "jobject object"
    args = "".join(f", {a.type.jni} {a.jni_name}" for a in native.args)
    extra = "".join(extra_args or ())
    return f"{head}(JNIEnv* env, {self_arg}{args}{extra}) {{\n"


def wrapper_args(native, auto_args):
    args = "env, " + ("clazz" if native.is_static else "object")
    args += "".join(f", {a.jni_name}" for a in native.args)
    args += "".join(f", {a.name}" for a in auto_args)
    return args


def setup_code(auto_args):
    code = ""
    for a in auto_args:
        if a.type.java.endswith("Buffer"):
            code += f"\t{a.type.c} {a.name} = ({a.type.c})(obj_{a.name}?env->GetDirectBufferAddress(obj_{a.name}):0);\n"
    for a in auto_args:
        if a.type.java == "String":
            code += f"\tchar* {a.name} = (char*)env->GetStringUTFChars(obj_{a.name}, 0);\n"
    return code + "\n"


def cleanup_code(auto_args):
    code = ""
    for a in auto_args:
        if a.type.java == "String":
            code += f"\tenv->ReleaseStringUTFChars(obj_{a.name}, {a.name});\n"
    return code + "\n"


def emit_native(native):
    """Emit one native method the way jnigen does.

    Methods with converted arguments are wrapped in a `wrapped_...` helper when
    the body contains a `return`, so the JNI arguments can be released after the
    call.  Bodies without a `return` get the setup/cleanup inlined around the
    body instead.
    """
    auto_args = native.auto_args
    ret = native.ret.jni
    out = ""
    if auto_args and "return" in native.body:
        extra_args = [f", {a.type.c} {a.name}" for a in auto_args]
        out += "static inline " + signature(f"{ret} wrapped_{native.jni_name}\n", native, extra_args)
        out += body_block(native)
        out += "}\n\n"
        out += "JNIEXPORT " + signature(f"{ret} JNICALL {native.jni_name}", native)
        out += setup_code(auto_args)
        out += f"\t{ret} JNI_returnValue = wrapped_{native.jni_name}({wrapper_args(native, auto_args)});\n\n"
        out += cleanup_code(auto_args)
        out += "\treturn JNI_returnValue;\n"
    else:
        out += "JNIEXPORT " + signature(f"{ret} JNICALL {native.jni_name}", native)
        out += setup_code(auto_args)
        out += body_block(native)
        out += cleanup_code(auto_args)
    out += "}\n\n"
    return out


def generate_cpp(segments, header_name):
    out = f'#include "{header_name}"\n'
    for segment in segments:
        if isinstance(segment, Section):
            out += f"\n//@line:{segment.line}\n{segment.code}"
        else:
            out += emit_native(segment)
    return out


def javac():
    return shutil.which("javac") or (
        str(pathlib.Path(shutil.which("java")).with_name("javac")) if shutil.which("java") else None
    )


def generate_header():
    """Produce the class header with `javac -h`, the way jnigen did with javah."""
    tool = javac()
    if tool is None:
        raise RuntimeError("javac not found; a JDK is required to generate the JNI header")
    sources = [str(p) for p in sorted(JAVA_DIR.rglob("*.java"))]
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run([tool, "-h", tmp, "-d", tmp, *sources], check=True)
        produced = pathlib.Path(tmp) / f"{NATIVES_CLASS.replace('.', '_')}.h"
        return produced.read_text(encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="verify that the generated files are up to date")
    args = parser.parse_args()

    java = JAVA_FILE.read_text(encoding="utf-8")
    segments = parse(java)
    header_name = JAVA_FILE.with_suffix(".h").name

    outputs = {
        OUT_DIR / (JAVA_FILE.stem + ".cpp"): generate_cpp(segments, header_name),
        OUT_DIR / header_name: generate_header(),
    }

    stale = []
    for path, content in outputs.items():
        current = path.read_text(encoding="utf-8") if path.exists() else None
        if current != content:
            stale.append(path)
            if not args.check:
                path.write_text(content, encoding="utf-8", newline="\n")

    for path in stale:
        print(("stale: " if args.check else "regenerated: ") + str(path.relative_to(ROOT)))
    if args.check and stale:
        return 1
    if not stale:
        print("up to date")
    return 0


if __name__ == "__main__":
    sys.exit(main())
