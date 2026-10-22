// SPDX-License-Identifier: GPL-3.0-or-later
// Prints a stable signature of every darktable plugin in a directory tree:
// module/ABI versions, params layout and introspected field defaults.
// Used to compare an engine-only plugin set against a desktop build.
#include <windows.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

// Mirrors src/common/introspection.h (darktable 5.6.2); only the members read here.
typedef struct header_t
{
  int type;
  const char *type_name, *name, *field_name, *description;
  size_t size, offset;
  void *so;
} header_t;
typedef struct { header_t h; float Min, Max, Default; } t_float;
typedef struct { header_t h; double Min, Max, Default; } t_double;
typedef struct { header_t h; char Min, Max, Default; } t_char;
typedef struct { header_t h; int8_t Min, Max; char Default; } t_int8;
typedef struct { header_t h; uint8_t Min, Max, Default; } t_uint8;
typedef struct { header_t h; short Min, Max, Default; } t_short;
typedef struct { header_t h; unsigned short Min, Max, Default; } t_ushort;
typedef struct { header_t h; int Min, Max, Default; } t_int;
typedef struct { header_t h; unsigned int Min, Max, Default; } t_uint;
typedef struct { header_t h; long Min, Max, Default; } t_long;
typedef struct { header_t h; unsigned long Min, Max, Default; } t_ulong;
typedef struct { header_t h; int Default; } t_bool;
typedef struct { header_t h; size_t count; int type; void *field; } t_array;
typedef struct { const char *name; int value; const char *description; } t_tuple;
typedef struct { header_t h; size_t entries; t_tuple *values; int Default; } t_enum;
typedef struct { header_t h; size_t entries; void **fields; } t_struct;
typedef struct
{
  int api_version, params_version;
  const char *type_name;
  size_t size;
  header_t *field;
  size_t self_size, default_params;
} introspection_t;

enum { T_OPAQUE = 1, T_FLOAT, T_DOUBLE, T_FLOATCOMPLEX, T_CHAR, T_INT8, T_UINT8, T_SHORT, T_USHORT,
       T_INT, T_UINT, T_LONG, T_ULONG, T_BOOL, T_ARRAY, T_ENUM, T_STRUCT, T_UNION };

static void dump(const header_t *f, int depth)
{
  if(!f || depth > 32) return;
  printf("  field %s type=%d size=%zu offset=%zu", f->name ? f->name : "?", f->type, f->size, f->offset);
  switch(f->type)
  {
    case T_FLOAT: { const t_float *v = (const void *)f; printf(" min=%.9g max=%.9g def=%.9g", v->Min, v->Max, v->Default); break; }
    case T_DOUBLE: { const t_double *v = (const void *)f; printf(" min=%.17g max=%.17g def=%.17g", v->Min, v->Max, v->Default); break; }
    case T_CHAR: { const t_char *v = (const void *)f; printf(" min=%d max=%d def=%d", v->Min, v->Max, v->Default); break; }
    case T_INT8: { const t_int8 *v = (const void *)f; printf(" min=%d max=%d def=%d", v->Min, v->Max, v->Default); break; }
    case T_UINT8: { const t_uint8 *v = (const void *)f; printf(" min=%u max=%u def=%u", v->Min, v->Max, v->Default); break; }
    case T_SHORT: { const t_short *v = (const void *)f; printf(" min=%d max=%d def=%d", v->Min, v->Max, v->Default); break; }
    case T_USHORT: { const t_ushort *v = (const void *)f; printf(" min=%u max=%u def=%u", v->Min, v->Max, v->Default); break; }
    case T_INT: { const t_int *v = (const void *)f; printf(" min=%d max=%d def=%d", v->Min, v->Max, v->Default); break; }
    case T_UINT: { const t_uint *v = (const void *)f; printf(" min=%u max=%u def=%u", v->Min, v->Max, v->Default); break; }
    case T_LONG: { const t_long *v = (const void *)f; printf(" min=%ld max=%ld def=%ld", v->Min, v->Max, v->Default); break; }
    case T_ULONG: { const t_ulong *v = (const void *)f; printf(" min=%lu max=%lu def=%lu", v->Min, v->Max, v->Default); break; }
    case T_BOOL: { const t_bool *v = (const void *)f; printf(" def=%d", v->Default); break; }
    case T_ENUM:
    {
      const t_enum *v = (const void *)f;
      printf(" def=%d values=", v->Default);
      for(const t_tuple *t = v->values; t && t->name; t++) printf("%s:%d,", t->name, t->value);
      break;
    }
    default: break;
  }
  printf("\n");
  if(f->type == T_ARRAY)
  {
    const t_array *v = (const void *)f;
    printf("  array %s count=%zu elemtype=%d\n", f->name ? f->name : "?", v->count, v->type);
    dump(v->field, depth + 1);
  }
  else if(f->type == T_STRUCT || f->type == T_UNION)
  {
    const t_struct *v = (const void *)f;
    for(size_t i = 0; v->fields && v->fields[i]; i++) dump(v->fields[i], depth + 1);
  }
}

int main(int argc, char **argv)
{
  for(int i = 1; i < argc; i++)
  {
    const char *path = argv[i];
    const char *base = strrchr(path, '\\');
    base = base ? base + 1 : path;
    HMODULE m = LoadLibraryExA(path, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
    if(!m)
    {
      printf("module %s LOAD-FAILED error=%lu\n", base, GetLastError());
      continue;
    }
    int (*dtv)(void) = (void *)GetProcAddress(m, "dt_module_dt_version");
    int (*modv)(void) = (void *)GetProcAddress(m, "dt_module_mod_version");
    introspection_t *(*intro)(void) = (void *)GetProcAddress(m, "get_introspection");
    int (*intro_init)(void *, int) = (void *)GetProcAddress(m, "introspection_init");
    printf("module %s dt_version=%d mod_version=%d\n", base, dtv ? dtv() : -1, modv ? modv() : -1);
    const introspection_t *in = intro ? intro() : NULL;
    // links the static field tables; the so pointer is only stored
    static char dummy_so[4096];
    if(in && intro_init && intro_init(dummy_so, in->api_version) != 0)
      printf("  introspection_init FAILED\n");
    if(in)
    {
      printf("  params api=%d version=%d type=%s size=%zu module_struct_size=%zu default_params_offset=%zu\n",
             in->api_version, in->params_version, in->type_name ? in->type_name : "?", in->size,
             in->self_size, in->default_params);
      dump(in->field, 0);
    }
  }
  return 0;
}
