#!/usr/bin/env python3
"""Adds the OwlexAi isolation extension (owlex_isolate.c) to a PRoot source tree.

Usage: patch.py PROOT_SOURCE_DIR
"""
import pathlib
import shutil
import sys

src = pathlib.Path(sys.argv[1]) / "src"
here = pathlib.Path(__file__).resolve().parent


def edit(path, old, new, count=1):
    p = src / path
    text = p.read_text()
    if new in text:
        return
    if text.count(old) < 1:
        sys.exit(f"patch.py: {old!r} not found in {path}")
    p.write_text(text.replace(old, new, count))


ext = src / "extension" / "owlex_isolate"
ext.mkdir(exist_ok=True)
shutil.copy(here / "owlex_isolate.c", ext / "owlex_isolate.c")

# Syscalls PRoot does not know yet: pidfd_open and pidfd_send_signal.
lst = src / "syscall" / "sysnums.list"
if "SYSNUM(pidfd_open)" not in lst.read_text():
    lst.write_text(lst.read_text() + "SYSNUM(pidfd_open)\nSYSNUM(pidfd_send_signal)\n")
for arch in ("arm64", "x86_64"):
    edit(f"syscall/sysnums-{arch}.h", "\t[ 439 ] = PR_faccessat2,",
         "\t[ 424 ] = PR_pidfd_send_signal,\n\t[ 434 ] = PR_pidfd_open,\n\t[ 439 ] = PR_faccessat2,")

edit("GNUmakefile", "\textension/extension.o\t\\\n",
     "\textension/extension.o\t\\\n\textension/owlex_isolate/owlex_isolate.o \\\n")
edit("extension/extension.h",
     "extern int port_switch_callback(",
     "extern int owlex_isolate_callback(Extension *extension, ExtensionEvent event, intptr_t d1, intptr_t d2);\n"
     "extern int port_switch_callback(")
edit("cli/proot.c",
     "static int handle_option_p(",
     "static int handle_option_owlex_isolate(Tracee *tracee, const Cli *cli UNUSED, const char *value)\n"
     "{\n"
     "\tif (initialize_extension(tracee, owlex_isolate_callback, value) < 0) {\n"
     "\t\tnote(tracee, ERROR, USER, \"isolation could not be set up\");\n"
     "\t\treturn -1;\n"
     "\t}\n"
     "\treturn 0;\n"
     "}\n\n"
     "static int handle_option_p(")
edit("cli/proot.h",
     "static int handle_option_p(",
     "static int handle_option_owlex_isolate(Tracee *tracee, const Cli *cli, const char *value);\n"
     "static int handle_option_p(")
edit("cli/proot.h",
     "        { .class = \"Extension options\",\n          .arguments = {\n                { .name = \"-p\",",
     "        { .class = \"Extension options\",\n"
     "          .arguments = {\n"
     "                { .name = \"--owlex-isolate\", .separator = '=', .value = \"path\" },\n"
     "                { .name = NULL, .separator = '\\0', .value = NULL } },\n"
     "          .handler = handle_option_owlex_isolate,\n"
     "          .description = \"Keep this guest apart from other processes, local ports and private networks.\",\n"
     "          .detail = \"\",\n"
     "        },\n"
     "        { .class = \"Extension options\",\n          .arguments = {\n                { .name = \"-p\",")
# Upstream uses strcmp and memset without the header, which newer clang refuses.
ash = src / "extension/ashmem_memfd/ashmem_memfd.c"
if ash.exists() and "#include <string.h>" not in ash.read_text():
    ash.write_text("#include <string.h>\n" + ash.read_text())
print("patch.py: isolation extension added")
