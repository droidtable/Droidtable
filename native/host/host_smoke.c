// SPDX-License-Identifier: GPL-3.0-or-later
#include "darkdroid_host.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#ifdef _WIN32
#include <windows.h>
#endif

static int parse_number(const char *text, unsigned long maximum, unsigned long *value)
{
  char *end = NULL;
  errno = 0;
  *value = strtoul(text, &end, 10);
  return *text && *text != '-' && end && !*end && !errno && *value <= maximum;
}

static int read_parameter_file(const char *path, uint8_t **params, uint32_t *params_size)
{
  FILE *file = fopen(path, "rb");
  if(!file) return 0;
  if(fseek(file, 0, SEEK_END) || ftell(file) <= 0)
  {
    fclose(file);
    return 0;
  }
  long length = ftell(file);
  if(length <= 0 || (unsigned long)length > UINT32_MAX || fseek(file, 0, SEEK_SET))
  {
    fclose(file);
    return 0;
  }
  uint8_t *buffer = malloc((size_t)length);
  if(!buffer)
  {
    fclose(file);
    return 0;
  }
  int ok = fread(buffer, 1, (size_t)length, file) == (size_t)length;
  fclose(file);
  if(!ok)
  {
    free(buffer);
    return 0;
  }
  *params = buffer;
  *params_size = (uint32_t)length;
  return 1;
}

static int run(int argc, char **argv)
{
  if(argc != 12 && argc != 15)
  {
    fprintf(stderr, "usage: host-smoke RESOURCES MODULES WORKSPACE RAW XMP DIMENSION CYCLES "
                    "EXPECTED_OPEN_STATUS EXPECTED_INIT_STATUS EXPECTED_RENDER_STATUS RENDER_TEST "
                    "[EDIT_OPERATION PARAMS_FILE INSTANCE_PRIORITY]\n");
    return 2;
  }
  const int edit_probe = argc == 15;
  unsigned long dimension, cycles, expected_open, expected_init, expected_render;
  if(!parse_number(argv[6], 32768, &dimension)
     || !parse_number(argv[7], 10, &cycles) || !cycles
     || !parse_number(argv[8], DD_OUTPUT_FAILED, &expected_open)
     || !parse_number(argv[9], DD_OUTPUT_FAILED, &expected_init)
     || !parse_number(argv[10], DD_NO_CHANGES, &expected_render)
     || (strcmp(argv[11], "none") && strcmp(argv[11], "missing-parent")
         && strcmp(argv[11], "decoder") && strcmp(argv[11], "lossy-sidecar")))
  {
    fprintf(stderr, "Invalid dimension, cycle count, expected status, or render test\n");
    return 2;
  }
  if(strlen(argv[3]) > 4000)
  {
    fprintf(stderr, "Workspace path too long\n");
    return 2;
  }
  char config[4096], cache[4096], temporary[4096], output[4096], staging[4096];
  snprintf(config, sizeof(config), "%s/config", argv[3]);
  snprintf(cache, sizeof(cache), "%s/cache", argv[3]);
  snprintf(temporary, sizeof(temporary), "%s/tmp", argv[3]);
  dd_host_options options = { config, cache, temporary, argv[1], argv[2] };
  dd_error error = { 0 };
  dd_image_handle image = 0, previous = 0;
  int failed = 0;
  if(dd_host_close(1, &error) != DD_INVALID_STATE) return 1;
  if(dd_host_initialize(NULL, &error) != DD_INVALID_ARGUMENT) return 1;
  dd_status init_status = dd_host_initialize(&options, &error);
  printf("initialize status=%d stage=%d native=%d message=%s\n",
         init_status, error.stage, error.native_code, error.message);
  if(init_status != expected_init) goto failure;
  if(expected_init != DD_OK)
    return error.stage == DD_STAGE_RESOURCE ? 0 : 1;
  if(dd_host_initialize(&options, &error) != DD_INVALID_STATE) goto failure;
  if(dd_host_open(NULL, argv[5], &image, &error) != DD_INVALID_ARGUMENT || image) goto failure;
  for(unsigned long iteration = 1; iteration <= cycles; ++iteration)
  {
    dd_status status = dd_host_open(argv[4], argv[5], &image, &error);
    printf("open status=%d stage=%d native=%d message=%s\n",
           status, error.stage, error.native_code, error.message);
    if(status != expected_open) goto failure;
    if(expected_open != DD_OK)
    {
      if(image) goto failure;
      if(dd_host_open(argv[4], argv[5], &image, &error) != expected_open || image) goto failure;
      break;
    }
    dd_history_report report = { 0 };
    status = dd_host_get_history_report(image, &report, &error);
    printf("history count=%u end=%u masks=%u order=%u editable=%u status=%d\n",
           report.history_count, report.history_end, report.mask_history_count,
           report.iop_order_version, report.editable_modules, status);
    if(status != DD_OK || report.struct_size != sizeof(report) || report.xmp_version != 5
       || report.history_end > report.history_count
       || (report.editable_modules & (DD_EDIT_CAPABILITY_EXPOSURE
                                      | DD_EDIT_CAPABILITY_LOCAL_CONTRAST))
            != (DD_EDIT_CAPABILITY_EXPOSURE | DD_EDIT_CAPABILITY_LOCAL_CONTRAST))
      goto failure;
    if(edit_probe)
    {
      unsigned long priority;
      uint8_t *params = NULL;
      uint32_t params_size = 0;
      if(!parse_number(argv[14], INT32_MAX, &priority)
         || !read_parameter_file(argv[13], &params, &params_size))
      {
        fprintf(stderr, "Cannot read native parameter edit probe\n");
        goto failure;
      }
      char original_path[4096];
      if(strlen(argv[13]) + sizeof(".original") > sizeof(original_path))
      {
        free(params);
        goto failure;
      }
      snprintf(original_path, sizeof(original_path), "%s.original", argv[13]);
      uint8_t *original_params = NULL;
      uint32_t original_size = 0;
      if(!read_parameter_file(original_path, &original_params, &original_size))
      {
        free(params);
        fprintf(stderr, "Cannot read unchanged parameter probe\n");
        goto failure;
      }
      status = dd_host_set_module_params(image, argv[12], (int32_t)priority,
                                         original_params, original_size, &error);
      free(original_params);
      if(status != DD_NO_CHANGES)
      {
        free(params);
        fprintf(stderr, "Opening native edit state changed the original parameters\n");
        goto failure;
      }
      dd_history_report initialized = { 0 };
      status = dd_host_get_history_report(image, &initialized, &error);
      if(status != DD_OK || memcmp(&initialized, &report, sizeof(report)))
      {
        free(params);
        fprintf(stderr, "Opening native edit state changed report: "
                        "history=%u/%u end=%u/%u masks=%u/%u order=%u/%u capabilities=%u/%u\n",
                report.history_count, initialized.history_count, report.history_end, initialized.history_end,
                report.mask_history_count, initialized.mask_history_count,
                report.iop_order_version, initialized.iop_order_version,
                report.editable_modules, initialized.editable_modules);
        goto failure;
      }
      snprintf(staging, sizeof(staging), "%s/initialized-%lu.xmp", argv[3], iteration);
      status = dd_host_write_sidecar(image, staging, &error);
      if(status != DD_OK)
      {
        free(params);
        goto failure;
      }
      printf("edit-initialize status=0 unchanged-history=1\n");
      status = dd_host_set_module_params(image, argv[12], (int32_t)priority,
                                         params, params_size, &error);
      printf("edit status=%d stage=%d message=%s\n", status, error.stage, error.message);
      if(status != DD_OK) { free(params); goto failure; }
      status = dd_host_set_module_params(image, argv[12], (int32_t)priority,
                                         params, params_size, &error);
      free(params);
      if(status != DD_NO_CHANGES) goto failure;
      dd_history_report edited = { 0 };
      status = dd_host_get_history_report(image, &edited, &error);
      if(status != DD_OK || edited.history_count != report.history_count + 1
         || edited.history_end != report.history_end + 1)
      {
        fprintf(stderr, "Native edit did not append exactly one active history item\n");
        goto failure;
      }
      report = edited;
    }
    if(expected_render == DD_OK)
    {
      snprintf(staging, sizeof(staging), "%s/sidecar-%lu.xmp", argv[3], iteration);
      status = dd_host_write_sidecar(image, staging, &error);
      printf("sidecar-write status=%d stage=%d message=%s\n", status, error.stage, error.message);
      if(!strcmp(argv[11], "lossy-sidecar"))
      {
        if(status != DD_UNSUPPORTED_HISTORY) goto failure;
        FILE *unexpected = fopen(staging, "rb");
        if(unexpected) { fclose(unexpected); goto failure; }
        if(dd_host_close(image, &error) != DD_OK) goto failure;
        image = 0;
        continue;
      }
      if(status != DD_OK)
      {
        fprintf(stderr, "Expected validated sidecar output, got status %d\n", status);
        goto failure;
      }
      if(dd_host_write_sidecar(image, staging, &error) != DD_OUTPUT_FAILED) goto failure;
    }
    if(previous && dd_host_close(previous, &error) != DD_INVALID_STATE) goto failure;
    dd_image_handle duplicate = 0;
    if(dd_host_open(argv[4], argv[5], &duplicate, &error) != DD_INVALID_STATE || duplicate) goto failure;
    if(dd_host_shutdown(&error) != DD_INVALID_STATE) goto failure;
    if(!strcmp(argv[11], "missing-parent"))
      snprintf(output, sizeof(output), "%s/missing-output/render-%lu.png", argv[3], iteration);
    else
      snprintf(output, sizeof(output), "%s/render-%lu.png", argv[3], iteration);
    status = dd_host_render(image, output, (uint32_t)dimension, &error);
    printf("render cycle=%lu status=%d stage=%d native=%d message=%s\n",
           iteration, status, error.stage, error.native_code, error.message);
    if(status != expected_render) goto failure;
    if(expected_render != DD_OK)
    {
      dd_stage expected_stage = !strcmp(argv[11], "decoder") ? DD_STAGE_DECODE : DD_STAGE_OUTPUT;
      if(error.stage != expected_stage
         || (!strcmp(argv[11], "decoder") && !error.native_code)) goto failure;
      if(dd_host_close(image, &error) != DD_OK) goto failure;
      previous = image;
      image = 0;
      break;
    }
    if(dd_host_render(image, output, 0, &error) != DD_IO_ERROR) goto failure;
    if(dd_host_close(image, &error) != DD_OK) goto failure;
    if(dd_host_close(image, &error) != DD_INVALID_STATE) goto failure;
    if(dd_host_render(image, output, 0, &error) != DD_INVALID_STATE) goto failure;
    previous = image;
    image = 0;
  }
  if(dd_host_shutdown(&error) != DD_OK) goto failure;
  if(dd_host_shutdown(&error) != DD_INVALID_STATE) return 1;
  puts("Host lifecycle checks passed");
  return 0;
failure:
  fprintf(stderr, "Host check failed: status=%d message=%s\n", error.code, error.message);
  failed = 1;
  if(image) dd_host_close(image, NULL);
  dd_host_shutdown(NULL);
  return failed;
}

#ifdef _WIN32
int wmain(int argc, wchar_t **wide)
{
  char **argv = calloc((size_t)argc + 1, sizeof(char *));
  if(!argv) return 1;
  for(int i = 0; i < argc; ++i)
  {
    int length = WideCharToMultiByte(CP_UTF8, 0, wide[i], -1, NULL, 0, NULL, NULL);
    argv[i] = malloc(length);
    if(!argv[i])
    {
      for(int j = 0; j < i; ++j) free(argv[j]);
      free(argv);
      return 1;
    }
    if(!WideCharToMultiByte(CP_UTF8, 0, wide[i], -1, argv[i], length, NULL, NULL))
    {
      for(int j = 0; j <= i; ++j) free(argv[j]);
      free(argv);
      return 1;
    }
  }
  int status = run(argc, argv);
  for(int i = 0; i < argc; ++i) free(argv[i]);
  free(argv);
  return status;
}
#else
int main(int argc, char **argv) { return run(argc, argv); }
#endif
