# Engine port helpers

Scripts used to separate GUI code from darktable's core when the engine
target (`DARKTABLE_ENGINE_ONLY`) was created in Step 2d. They are kept for
porting the patch queue to new darktable releases (see
`docs/darktable-fork.md`). All Python scripts edit files in place, keep line
endings, and wrap code in `#ifndef DARKTABLE_ENGINE_ONLY` ... `#endif`. Run
them with the MSYS2 Python
(`D:\privat\Programming\darkdroid-build\msys64\ucrt64\bin\python.exe`) and
review every diff: they are text tools, not C parsers.

## Typical loop for a new or changed module

1. `Invoke-EngineBuildLog.ps1 -Targets <module or lib_darktable>` builds with
   `ninja -k 0` and lists the failing objects and fatal errors.
2. `autoguard.py <log> <darktable src root>` guards GUI-only helper functions
   in `src/iop` that the log shows failing. It prints a manual-review list
   for anything touching the module API or file scope.
3. `iopguard.py <files>` guards GUI includes and the IOP GUI callbacks
   (`gui_init`, `gui_update`, mouse handlers, ...).
4. Fix the rest with the targeted tools below, rebuild, and repeat until the
   log is clean. Then run the validation gate in `docs/darktable-fork.md`.

## Tools

| Script | Purpose |
| --- | --- |
| `Invoke-EngineBuildLog.ps1` | Build targets, write a log, summarise failures. |
| `autoguard.py log src` | Guard failing GUI-only IOP helpers from a compiler log. |
| `iopguard.py file...` | Guard GUI includes and IOP GUI API callbacks. |
| `maskguard.py file field...` | Guard mask function-table entries and the static functions they reference. |
| `guardname.py file name...` | Guard top-level function definitions by name. |
| `guardfn.py file "signature prefix"...` | Guard a function whose first line starts with the prefix. |
| `guardlines.py file a:b...` | Guard 1-based inclusive line ranges. |
| `guardif.py file start:ifline...` | Guard from `start` to the end of the if-block at `ifline`. |
| `guardblock.py file line[:else]...` | Guard an if-block, optionally with its else branch. |
| `guardrange.py file start end` | Guard from a unique line prefix to a matching end line. |
| `guardmarkers.py file spec.json` | Guard several `[start prefix, end prefix)` ranges. |
| `unguardname.py file name...` | Remove a guard around a function found by name. |
| `unguardfn.py file "signature prefix"...` | Remove a guard around a function found by signature. |
| `enclosing.py file line...` | Print the enclosing function of each line (map errors to functions). |
| `guifuncs.py file [regex]` | List functions that use GTK/GDK/GUI APIs. |
| `repl.py file spec.json` | Apply `[old, new]` replacements, each required to match exactly once. |
