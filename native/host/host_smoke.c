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

static int run(int argc, char **argv)
{
  if(argc != 12)
  {
    fprintf(stderr, "usage: host-smoke RESOURCES MODULES WORKSPACE RAW XMP DIMENSION CYCLES "
                    "EXPECTED_OPEN_STATUS EXPECTED_INIT_STATUS EXPECTED_RENDER_STATUS RENDER_TEST\n");
    return 2;
  }
  unsigned long dimension, cycles, expected_open, expected_init, expected_render;
  if(!parse_number(argv[6], 32768, &dimension)
     || !parse_number(argv[7], 10, &cycles) || !cycles
     || !parse_number(argv[8], DD_OUTPUT_FAILED, &expected_open)
     || !parse_number(argv[9], DD_OUTPUT_FAILED, &expected_init)
     || !parse_number(argv[10], DD_OUTPUT_FAILED, &expected_render)
     || (strcmp(argv[11], "none") && strcmp(argv[11], "missing-parent")
         && strcmp(argv[11], "decoder")))
  {
    fprintf(stderr, "Invalid dimension, cycle count, expected status, or render test\n");
    return 2;
  }
  if(strlen(argv[3]) > 4000)
  {
    fprintf(stderr, "Workspace path too long\n");
    return 2;
  }
  char config[4096], cache[4096], temporary[4096], output[4096];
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
