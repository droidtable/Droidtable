// SPDX-License-Identifier: GPL-3.0-or-later
/* JNI boundary of the Android engine process. Thin: it converts arguments, calls the C ABI in
 * droidtable_host.h and returns a NativeResult. Native handles are opaque numbers and never leave
 * the :engine process. Load this library only in that process. */
#include "droidtable_host.h"
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <unwind.h>

/* darktable reports through stdout/stderr, which Android discards for apps. Forward both to logcat
 * (tag DroidtableNative) so that fatal exits and decoder messages are visible. */
static void *forward_output(void *argument)
{
  int fd = (int)(intptr_t)argument;
  char buffer[2048];
  size_t length = 0;
  for(;;)
  {
    ssize_t count = read(fd, buffer + length, sizeof(buffer) - 1 - length);
    if(count <= 0) break;
    length += (size_t)count;
    char *start = buffer;
    char *newline;
    while((newline = memchr(start, '\n', buffer + length - start)))
    {
      *newline = '\0';
      __android_log_write(ANDROID_LOG_INFO, "DroidtableNative", start);
      start = newline + 1;
    }
    length = (size_t)(buffer + length - start);
    memmove(buffer, start, length);
    if(length == sizeof(buffer) - 1)
    {
      buffer[length] = '\0';
      __android_log_write(ANDROID_LOG_INFO, "DroidtableNative", buffer);
      length = 0;
    }
  }
  return NULL;
}

typedef struct { int count; } backtrace_state;

static _Unwind_Reason_Code backtrace_frame(struct _Unwind_Context *context, void *argument)
{
  backtrace_state *state = argument;
  uintptr_t pc = _Unwind_GetIP(context);
  if(pc && state->count < 24)
  {
    Dl_info info;
    if(dladdr((void *)pc, &info) && info.dli_fname)
      __android_log_print(ANDROID_LOG_ERROR, "DroidtableNative", "exit() backtrace #%d %s+0x%lx (%s)", state->count,
                          info.dli_fname, (unsigned long)(pc - (uintptr_t)info.dli_fbase),
                          info.dli_sname ? info.dli_sname : "?");
    state->count++;
  }
  return _URC_NO_REASON;
}

static void drain_output_at_exit(void)
{
  backtrace_state state = { 0 };
  _Unwind_Backtrace(backtrace_frame, &state);
  fflush(stdout);
  fflush(stderr);
  usleep(300000); /* let the forwarder read what darktable wrote just before exit() */
}

static void redirect_output(void)
{
  int fds[2];
  pthread_t thread;
  if(pipe(fds) != 0) return;
  setvbuf(stdout, NULL, _IOLBF, 0);
  setvbuf(stderr, NULL, _IONBF, 0);
  if(dup2(fds[1], STDOUT_FILENO) < 0 || dup2(fds[1], STDERR_FILENO) < 0) return;
  close(fds[1]);
  if(pthread_create(&thread, NULL, forward_output, (void *)(intptr_t)fds[0]) == 0) pthread_detach(thread);
  atexit(drain_output_at_exit);
}

/* Slash-separated names; they must match the Kotlin package `droidtable.engine`. */
#ifndef DROIDTABLE_NATIVE_ENGINE_CLASS
#define DROIDTABLE_NATIVE_ENGINE_CLASS "droidtable/engine/NativeLibrary"
#endif
#ifndef DROIDTABLE_NATIVE_RESULT_CLASS
#define DROIDTABLE_NATIVE_RESULT_CLASS "droidtable/engine/NativeResult"
#endif
#ifndef DROIDTABLE_NATIVE_LENS_RESULT_CLASS
#define DROIDTABLE_NATIVE_LENS_RESULT_CLASS "droidtable/engine/NativeLensResult"
#endif
#ifndef DROIDTABLE_NATIVE_VALUE_RESULT_CLASS
#define DROIDTABLE_NATIVE_VALUE_RESULT_CLASS "droidtable/engine/NativeValueResult"
#endif
#ifndef DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS
#define DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS "droidtable/engine/NativeFloatsResult"
#endif

static jclass result_class;
static jmethodID result_constructor;
static jmethodID named_result_constructor;
static jclass lens_result_class;
static jmethodID lens_result_constructor;
static jclass value_result_class;
static jmethodID value_result_constructor;
static jclass floats_result_class;
static jmethodID floats_result_constructor;

static jobject make_result(JNIEnv *env, dd_status status, const dd_error *error, dd_image_handle handle)
{
  jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error->message);
  if(!message) return NULL;
  jobject result = (*env)->NewObject(env, result_class, result_constructor, (jint)status,
                                     (jint)(status == DD_OK ? DD_STAGE_NONE : error->stage),
                                     (jint)(status == DD_OK ? 0 : error->native_code), message,
                                     (jlong)handle);
  (*env)->DeleteLocalRef(env, message);
  return result;
}

/* Returns NULL (with a Java exception pending) when a string cannot be converted. */
static char *copy_string(JNIEnv *env, jstring text)
{
  if(!text) return NULL;
  const char *chars = (*env)->GetStringUTFChars(env, text, NULL);
  if(!chars) return NULL;
  char *copy = strdup(chars);
  (*env)->ReleaseStringUTFChars(env, text, chars);
  return copy;
}

static void free_all(char **strings, int count)
{
  for(int i = 0; i < count; ++i) free(strings[i]);
}

static jobject invalid_argument(JNIEnv *env)
{
  dd_error error = { DD_INVALID_ARGUMENT, DD_STAGE_NONE, 0, "Missing or invalid argument" };
  return make_result(env, DD_INVALID_ARGUMENT, &error, 0);
}

static jobject native_initialize(JNIEnv *env, jclass type, jstring config, jstring cache, jstring temporary,
                                 jstring resources, jstring modules)
{
  (void)type;
  char *strings[5] = { copy_string(env, config), copy_string(env, cache), copy_string(env, temporary),
                       copy_string(env, resources), copy_string(env, modules) };
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    dd_error error = { 0 };
    if(!strings[0] || !strings[1] || !strings[2] || !strings[3] || !strings[4])
      result = invalid_argument(env);
    else
    {
      dd_host_options options = { strings[0], strings[1], strings[2], strings[3], strings[4] };
      dd_status status = dd_host_initialize(&options, &error);
      result = make_result(env, status, &error, 0);
    }
  }
  free_all(strings, 5);
  return result;
}

static jobject native_open(JNIEnv *env, jclass type, jstring raw, jstring sidecar)
{
  (void)type;
  char *strings[2] = { copy_string(env, raw), copy_string(env, sidecar) };
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    /* strings[1] (the sidecar) may be NULL: the RAW then opens with the default history of a fresh import. */
    if(!strings[0]) result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      dd_image_handle handle = 0;
      dd_status status = dd_host_open(strings[0], strings[1], &handle, &error);
      result = make_result(env, status, &error, handle);
    }
  }
  free_all(strings, 2);
  return result;
}

static jobject render_with(JNIEnv *env, jlong handle, jstring output, jint max_dimension,
                           dd_status (*render)(dd_image_handle, const char *, uint32_t, dd_error *))
{
  char *path = copy_string(env, output);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    if(!path || max_dimension < 0) result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      dd_status status = render((dd_image_handle)handle, path, (uint32_t)max_dimension, &error);
      result = make_result(env, status, &error, 0);
    }
  }
  free(path);
  return result;
}

static jobject native_render(JNIEnv *env, jclass type, jlong handle, jstring output, jint max_dimension)
{
  (void)type;
  return render_with(env, handle, output, max_dimension, dd_host_render);
}

static jobject native_render_preview(JNIEnv *env, jclass type, jlong handle, jstring output, jint max_dimension)
{
  (void)type;
  return render_with(env, handle, output, max_dimension, dd_host_render_preview);
}

static jobject native_render_mask(JNIEnv *env, jclass type, jlong handle, jstring operation, jint priority,
                                  jstring output, jint max_dimension, jint maskdisplay)
{
  (void)type;
  char *op = copy_string(env, operation);
  char *path = copy_string(env, output);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    if(!op || !path || max_dimension < 0) result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      dd_status status = dd_host_render_mask((dd_image_handle)handle, op, (int32_t)priority,
                                             path, (uint32_t)max_dimension, (uint32_t)maskdisplay, &error);
      result = make_result(env, status, &error, 0);
    }
  }
  free(op);
  free(path);
  return result;
}

static jobject native_set_module_params(JNIEnv *env, jclass type, jlong handle, jstring operation, jint priority,
                                        jbyteArray params, jboolean enabled, jstring label)
{
  (void)type;
  char *name = copy_string(env, operation);
  char *instance_label = label ? copy_string(env, label) : NULL;
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    jsize size = params ? (*env)->GetArrayLength(env, params) : 0;
    if(!name || size <= 0) result = invalid_argument(env);
    else
    {
      jbyte *bytes = (*env)->GetByteArrayElements(env, params, NULL);
      if(bytes)
      {
        dd_error error = { 0 };
        dd_status status = dd_host_set_module_state((dd_image_handle)handle, name, (int32_t)priority,
                                                    (const uint8_t *)bytes, (uint32_t)size,
                                                    enabled ? 1 : 0, instance_label, &error);
        (*env)->ReleaseByteArrayElements(env, params, bytes, JNI_ABORT);
        result = make_result(env, status, &error, 0);
      }
    }
  }
  free(name);
  free(instance_label);
  return result;
}

static jobject native_set_module_mask(JNIEnv *env, jclass type, jlong handle, jstring operation, jint priority,
                                      jbyteArray params, jboolean enabled, jstring label,
                                      jbyteArray blend, jbyteArray forms)
{
  (void)type;
  char *name = copy_string(env, operation);
  char *instance_label = label ? copy_string(env, label) : NULL;
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    jsize size = params ? (*env)->GetArrayLength(env, params) : 0;
    jsize blend_size = blend ? (*env)->GetArrayLength(env, blend) : 0;
    jsize forms_size = forms ? (*env)->GetArrayLength(env, forms) : 0;
    if(!name || size <= 0) result = invalid_argument(env);
    else
    {
      jbyte *bytes = (*env)->GetByteArrayElements(env, params, NULL);
      jbyte *blend_bytes = blend ? (*env)->GetByteArrayElements(env, blend, NULL) : NULL;
      jbyte *forms_bytes = forms ? (*env)->GetByteArrayElements(env, forms, NULL) : NULL;
      if(bytes && (!blend || blend_bytes) && (!forms || forms_bytes))
      {
        dd_error error = { 0 };
        dd_status status = dd_host_set_module_mask((dd_image_handle)handle, name, (int32_t)priority,
                                                   (const uint8_t *)bytes, (uint32_t)size,
                                                   enabled ? 1 : 0, instance_label,
                                                   (const uint8_t *)blend_bytes, (uint32_t)blend_size,
                                                   (const uint8_t *)forms_bytes, (uint32_t)forms_size, &error);
        result = make_result(env, status, &error, 0);
      }
      else if(!result) result = invalid_argument(env);
      if(bytes) (*env)->ReleaseByteArrayElements(env, params, bytes, JNI_ABORT);
      if(blend_bytes) (*env)->ReleaseByteArrayElements(env, blend, blend_bytes, JNI_ABORT);
      if(forms_bytes) (*env)->ReleaseByteArrayElements(env, forms, forms_bytes, JNI_ABORT);
    }
  }
  free(name);
  free(instance_label);
  return result;
}

static jobject native_lens_defaults(JNIEnv *env, jclass type, jlong handle)
{
  (void)type;
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    dd_error error = { 0 };
    dd_lens_defaults defaults;
    memset(&defaults, 0, sizeof(defaults));
    dd_status status = dd_host_lens_defaults((dd_image_handle)handle, &defaults, &error);
    jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
    jbyteArray params = (*env)->NewByteArray(env, (jsize)defaults.params_size);
    if(message && params)
    {
      if(defaults.params_size > 0)
        (*env)->SetByteArrayRegion(env, params, 0, (jsize)defaults.params_size, (const jbyte *)defaults.params);
      result = (*env)->NewObject(env, lens_result_class, lens_result_constructor, (jint)status,
                                  (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                  (jint)(status == DD_OK ? 0 : error.native_code), message,
                                  (jboolean)(defaults.found != 0), params);
    }
    if(message) (*env)->DeleteLocalRef(env, message);
    if(params) (*env)->DeleteLocalRef(env, params);
    if(!result) result = invalid_argument(env);
  }
  return result;
}

static jobject native_exposure_auto(JNIEnv *env, jclass type, jlong handle, jdoubleArray box, jdouble target_l)
{
  (void)type;
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    jdouble *elements = box ? (*env)->GetDoubleArrayElements(env, box, NULL) : NULL;
    if(!elements || (*env)->GetArrayLength(env, box) != 4)
      result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      double ev = 0.0;
      dd_status status = dd_host_exposure_auto((dd_image_handle)handle, elements, target_l, &ev, &error);
      (*env)->ReleaseDoubleArrayElements(env, box, elements, JNI_ABORT);
      jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
      if(message)
      {
        result = (*env)->NewObject(env, value_result_class, value_result_constructor, (jint)status,
                                    (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                    (jint)(status == DD_OK ? 0 : error.native_code), message, (jdouble)ev);
        (*env)->DeleteLocalRef(env, message);
      }
      if(!result) result = invalid_argument(env);
    }
  }
  return result;
}

static jobject native_color_balance_auto(JNIEnv *env, jclass type, jlong handle, jdoubleArray box, jint fulcrum)
{
  (void)type;
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    jdouble *elements = box ? (*env)->GetDoubleArrayElements(env, box, NULL) : NULL;
    if(!elements || (*env)->GetArrayLength(env, box) != 4)
      result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      double value = 0.0;
      dd_status status = dd_host_color_balance_auto((dd_image_handle)handle, elements, (int32_t)fulcrum, &value, &error);
      (*env)->ReleaseDoubleArrayElements(env, box, elements, JNI_ABORT);
      jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
      if(message)
      {
        result = (*env)->NewObject(env, value_result_class, value_result_constructor, (jint)status,
                                    (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                    (jint)(status == DD_OK ? 0 : error.native_code), message, (jdouble)value);
        (*env)->DeleteLocalRef(env, message);
      }
      if(!result) result = invalid_argument(env);
    }
  }
  return result;
}

static jobject native_hue_auto(JNIEnv *env, jclass type, jlong handle, jdoubleArray box)
{
  (void)type;
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    jdouble *elements = box ? (*env)->GetDoubleArrayElements(env, box, NULL) : NULL;
    if(!elements || (*env)->GetArrayLength(env, box) != 4)
      result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      double hue = 0.0;
      dd_status status = dd_host_hue_auto((dd_image_handle)handle, elements, &hue, &error);
      (*env)->ReleaseDoubleArrayElements(env, box, elements, JNI_ABORT);
      jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
      if(message)
      {
        result = (*env)->NewObject(env, value_result_class, value_result_constructor, (jint)status,
                                    (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                    (jint)(status == DD_OK ? 0 : error.native_code), message, (jdouble)hue);
        (*env)->DeleteLocalRef(env, message);
      }
      if(!result) result = invalid_argument(env);
    }
  }
  return result;
}

/* A dd_status + one double as a value result; [message] is the error text on failure. */
static jobject value_result(JNIEnv *env, dd_status status, const dd_error *error, double value)
{
  jobject result = NULL;
  jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error->message);
  if(message)
  {
    result = (*env)->NewObject(env, value_result_class, value_result_constructor, (jint)status,
                               (jint)(status == DD_OK ? DD_STAGE_NONE : error->stage),
                               (jint)(status == DD_OK ? 0 : error->native_code), message, (jdouble)value);
    (*env)->DeleteLocalRef(env, message);
  }
  return result ? result : invalid_argument(env);
}

static jobject native_agx_pick(JNIEnv *env, jclass type, jlong handle, jdoubleArray box, jint priority, jint stat)
{
  (void)type;
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    jdouble *elements = box ? (*env)->GetDoubleArrayElements(env, box, NULL) : NULL;
    if(!elements || (*env)->GetArrayLength(env, box) != 4)
    {
      if(elements) (*env)->ReleaseDoubleArrayElements(env, box, elements, JNI_ABORT);
      result = invalid_argument(env);
    }
    else
    {
      dd_error error = { 0 };
      double value = 0.0;
      dd_status status = dd_host_agx_pick((dd_image_handle)handle, elements, (int32_t)priority, (int32_t)stat, &value, &error);
      (*env)->ReleaseDoubleArrayElements(env, box, elements, JNI_ABORT);
      result = value_result(env, status, &error, value);
    }
  }
  return result;
}

static jobject native_effective_exposure(JNIEnv *env, jclass type, jlong handle)
{
  (void)type;
  if((*env)->ExceptionCheck(env)) return NULL;
  dd_error error = { 0 };
  double value = 0.0;
  dd_status status = dd_host_effective_exposure((dd_image_handle)handle, &value, &error);
  return value_result(env, status, &error, value);
}

/* dd_host_mask_geometry ([op] NULL) or dd_host_module_geometry as a floats result. */
static jobject geometry_result(JNIEnv *env, jlong handle, const char *op, jint priority, jint grid)
{
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    dd_error error = { 0 };
    dd_status status;
    float *values = NULL;
    uint32_t count = 0;
    if(grid < DD_MASK_GRID_MIN || grid > DD_MASK_GRID_MAX)
    {
      status = DD_INVALID_ARGUMENT;
      error.code = status;
      snprintf(error.message, sizeof(error.message), "Mask geometry grid out of range");
    }
    else
    {
      count = DD_MASK_GEOMETRY_COUNT(grid);
      values = calloc(count, sizeof(float));
      if(values)
        status = op ? dd_host_module_geometry((dd_image_handle)handle, op, (int32_t)priority, (uint32_t)grid,
                                              values, count, &error)
                    : dd_host_mask_geometry((dd_image_handle)handle, (uint32_t)grid, values, count, &error);
      else
      {
        status = DD_MEMORY_FAILED;
        error.code = status;
        snprintf(error.message, sizeof(error.message), "Cannot allocate the mask geometry");
      }
    }
    const jsize length = status == DD_OK ? (jsize)count : 0;
    jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
    jfloatArray array = (*env)->NewFloatArray(env, length);
    if(message && array)
    {
      if(length > 0) (*env)->SetFloatArrayRegion(env, array, 0, length, values);
      result = (*env)->NewObject(env, floats_result_class, floats_result_constructor, (jint)status,
                                  (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                  (jint)(status == DD_OK ? 0 : error.native_code), message, array);
    }
    free(values);
    if(message) (*env)->DeleteLocalRef(env, message);
    if(array) (*env)->DeleteLocalRef(env, array);
    if(!result) result = invalid_argument(env);
  }
  return result;
}

static jobject native_mask_geometry(JNIEnv *env, jclass type, jlong handle, jint grid)
{
  (void)type;
  return geometry_result(env, handle, NULL, 0, grid);
}

static jobject native_module_geometry(JNIEnv *env, jclass type, jlong handle, jstring operation, jint priority,
                                      jint grid)
{
  (void)type;
  char *op = copy_string(env, operation);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
    result = (!op || priority < 0) ? invalid_argument(env) : geometry_result(env, handle, op, priority, grid);
  free(op);
  return result;
}

/* dd_host_focus_frame as a floats result (protocol 18). */
static jobject native_focus_frame(JNIEnv *env, jclass type, jlong handle)
{
  (void)type;
  dd_error error = { 0 };
  float values[DD_FOCUS_FRAME_COUNT];
  const dd_status status = dd_host_focus_frame((dd_image_handle)handle, values, DD_FOCUS_FRAME_COUNT, &error);
  const jsize length = status == DD_OK ? (jsize)DD_FOCUS_FRAME_COUNT : 0;
  jobject result = NULL;
  jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
  jfloatArray array = (*env)->NewFloatArray(env, length);
  if(message && array)
  {
    if(length > 0) (*env)->SetFloatArrayRegion(env, array, 0, length, values);
    result = (*env)->NewObject(env, floats_result_class, floats_result_constructor, (jint)status,
                                (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                (jint)(status == DD_OK ? 0 : error.native_code), message, array);
  }
  if(message) (*env)->DeleteLocalRef(env, message);
  if(array) (*env)->DeleteLocalRef(env, array);
  return result;
}

/* dd_host_preview_full_size as a floats result (protocol 20): the processed full-resolution width and height. */
static jobject native_preview_full_size(JNIEnv *env, jclass type, jlong handle)
{
  (void)type;
  dd_error error = { 0 };
  float values[2] = { 0 };
  const dd_status status = dd_host_preview_full_size((dd_image_handle)handle, values, &error);
  const jsize length = status == DD_OK ? 2 : 0;
  jobject result = NULL;
  jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
  jfloatArray array = (*env)->NewFloatArray(env, length);
  if(message && array)
  {
    if(length > 0) (*env)->SetFloatArrayRegion(env, array, 0, length, values);
    result = (*env)->NewObject(env, floats_result_class, floats_result_constructor, (jint)status,
                                (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                (jint)(status == DD_OK ? 0 : error.native_code), message, array);
  }
  if(message) (*env)->DeleteLocalRef(env, message);
  if(array) (*env)->DeleteLocalRef(env, array);
  return result;
}

/* dd_host_render_region as a floats result (protocol 19): the rendered rectangle (x0, y0, x1, y1), preview w, h. */static jobject native_render_retouch_scale(JNIEnv *env, jclass type, jlong handle, jint priority, jboolean auto_levels,
                                           jstring output, jint max_dimension)
{
  (void)type;
  char *path = copy_string(env, output);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    dd_error error = { 0 };
    float out[3] = { 0 };
    dd_status status;
    if(!path || max_dimension < 0)
    {
      status = DD_INVALID_ARGUMENT;
      snprintf(error.message, sizeof(error.message), "Invalid retouch scale arguments");
    }
    else
    {
      status = dd_host_render_retouch_scale((dd_image_handle)handle, (int32_t)priority, auto_levels ? 1 : 0, path,
                                            (uint32_t)max_dimension, out, &error);
    }
    const jsize length = status == DD_OK ? 3 : 0;
    jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
    jfloatArray array = (*env)->NewFloatArray(env, length);
    if(message && array)
    {
      if(length > 0) (*env)->SetFloatArrayRegion(env, array, 0, length, out);
      result = (*env)->NewObject(env, floats_result_class, floats_result_constructor, (jint)status,
                                  (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                  (jint)(status == DD_OK ? 0 : error.native_code), message, array);
    }
    if(message) (*env)->DeleteLocalRef(env, message);
    if(array) (*env)->DeleteLocalRef(env, array);
  }
  free(path);
  return result;
}

static jobject native_render_region(JNIEnv *env, jclass type, jlong handle, jstring output, jint preview_max,                                    jfloat x0, jfloat y0, jfloat x1, jfloat y1, jint target_width)
{
  (void)type;
  char *path = copy_string(env, output);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    dd_error error = { 0 };
    float out[DD_REGION_RESULT_COUNT] = { 0 };
    dd_status status;
    if(!path || preview_max < 0 || target_width < 0)
    {
      status = DD_INVALID_ARGUMENT;
      snprintf(error.message, sizeof(error.message), "Invalid zoomed-view arguments");
    }
    else
    {
      const float rect[4] = { x0, y0, x1, y1 };
      status = dd_host_render_region((dd_image_handle)handle, path, (uint32_t)preview_max, rect,
                                     (uint32_t)target_width, out, &error);
    }
    const jsize length = status == DD_OK ? DD_REGION_RESULT_COUNT : 0;
    jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
    jfloatArray array = (*env)->NewFloatArray(env, length);
    if(message && array)
    {
      if(length > 0) (*env)->SetFloatArrayRegion(env, array, 0, length, out);
      result = (*env)->NewObject(env, floats_result_class, floats_result_constructor, (jint)status,
                                  (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                  (jint)(status == DD_OK ? 0 : error.native_code), message, array);
    }
    if(message) (*env)->DeleteLocalRef(env, message);
    if(array) (*env)->DeleteLocalRef(env, array);
  }
  free(path);
  return result;
}

/* A floats result: [length] values on success, none on failure. */
static jobject floats_result(JNIEnv *env, dd_status status, const dd_error *error, const float *values, jsize length)
{
  jobject result = NULL;
  if(status != DD_OK) length = 0;
  jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error->message);
  jfloatArray array = (*env)->NewFloatArray(env, length);
  if(message && array)
  {
    if(length > 0) (*env)->SetFloatArrayRegion(env, array, 0, length, values);
    result = (*env)->NewObject(env, floats_result_class, floats_result_constructor, (jint)status,
                               (jint)(status == DD_OK ? DD_STAGE_NONE : error->stage),
                               (jint)(status == DD_OK ? 0 : error->native_code), message, array);
  }
  if(message) (*env)->DeleteLocalRef(env, message);
  if(array) (*env)->DeleteLocalRef(env, array);
  return result;
}

/* dd_host_ashift_points (protocol 24): the input width and height, then the mapped (x, y) pairs. */
static jobject native_ashift_points(JNIEnv *env, jclass type, jlong handle, jint priority, jint direction,
                                    jfloatArray points)
{
  (void)type;
  const jsize length = points ? (*env)->GetArrayLength(env, points) : -1;
  if(length < 0 || length % 2 || length > 2 * DD_ASHIFT_POINTS_MAX) return invalid_argument(env);
  float values[2 + 2 * DD_ASHIFT_POINTS_MAX] = { 0 };
  if(length > 0) (*env)->GetFloatArrayRegion(env, points, 0, length, values + 2);
  if((*env)->ExceptionCheck(env)) return NULL;
  dd_error error = { 0 };
  const dd_status status = dd_host_ashift_points((dd_image_handle)handle, (int32_t)priority, (int32_t)direction,
                                                 values + 2, (uint32_t)(length / 2), values, &error);
  jobject result = floats_result(env, status, &error, values, 2 + length);
  return result ? result : invalid_argument(env);
}

/* dd_host_ashift_input (protocol 24): the buffer goes to [output]; width, height, x/y offset and scale come back. */
static jobject native_ashift_input(JNIEnv *env, jclass type, jlong handle, jint priority, jstring output)
{
  (void)type;
  char *path = copy_string(env, output);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    if(!path) result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      float info[5] = { 0 };
      const dd_status status = dd_host_ashift_input((dd_image_handle)handle, (int32_t)priority, path, info, &error);
      result = floats_result(env, status, &error, info, 5);
      if(!result) result = invalid_argument(env);
    }
  }
  free(path);
  return result;
}

/* dd_host_set_focus (protocol 18); a null operation clears the focus. */
static jobject native_set_focus(JNIEnv *env, jclass type, jlong handle, jstring operation, jint priority)
{
  (void)type;
  char *op = copy_string(env, operation);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    if(operation && !op) result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      const dd_status status = dd_host_set_focus((dd_image_handle)handle, op, (int32_t)priority, &error);
      result = make_result(env, status, &error, 0);
    }
  }
  free(op);
  return result;
}

/* dd_host_module_defaults as a lens-style result: found = success, params = the module's default params. */
static jobject native_module_defaults(JNIEnv *env, jclass type, jlong handle, jstring operation, jint priority)
{
  (void)type;
  char *op = copy_string(env, operation);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    if(!op) result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      uint8_t buffer[16384];
      uint32_t size = 0, modversion = 0;
      dd_status status = dd_host_module_defaults((dd_image_handle)handle, op, (int32_t)priority, buffer, sizeof(buffer),
                                                 &size, &modversion, &error);
      if(status != DD_OK) size = 0;
      jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
      jbyteArray params = (*env)->NewByteArray(env, (jsize)size);
      if(message && params)
      {
        if(size > 0) (*env)->SetByteArrayRegion(env, params, 0, (jsize)size, (const jbyte *)buffer);
        result = (*env)->NewObject(env, lens_result_class, lens_result_constructor, (jint)status,
                                   (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                   (jint)(status == DD_OK ? 0 : error.native_code), message,
                                   (jboolean)(status == DD_OK), params);
      }
      if(message) (*env)->DeleteLocalRef(env, message);
      if(params) (*env)->DeleteLocalRef(env, params);
      if(!result) result = invalid_argument(env);
    }
  }
  free(op);
  return result;
}

/* dd_host_pick_stats as a floats result (DD_PICK_STATS_COUNT values on success, none on failure). */
static jobject native_pick_stats(JNIEnv *env, jclass type, jlong handle, jstring operation, jint priority,
                                 jdoubleArray box)
{
  (void)type;
  char *op = copy_string(env, operation);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    jdouble *elements = box ? (*env)->GetDoubleArrayElements(env, box, NULL) : NULL;
    if(!op || !elements || (*env)->GetArrayLength(env, box) != 4)
    {
      if(elements) (*env)->ReleaseDoubleArrayElements(env, box, elements, JNI_ABORT);
      result = invalid_argument(env);
    }
    else
    {
      dd_error error = { 0 };
      float values[DD_PICK_STATS_COUNT] = { 0 };
      dd_status status = dd_host_pick_stats((dd_image_handle)handle, op, (int32_t)priority, elements, values, &error);
      (*env)->ReleaseDoubleArrayElements(env, box, elements, JNI_ABORT);
      const jsize length = status == DD_OK ? DD_PICK_STATS_COUNT : 0;
      jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
      jfloatArray array = (*env)->NewFloatArray(env, length);
      if(message && array)
      {
        if(length > 0) (*env)->SetFloatArrayRegion(env, array, 0, length, values);
        result = (*env)->NewObject(env, floats_result_class, floats_result_constructor, (jint)status,
                                   (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                   (jint)(status == DD_OK ? 0 : error.native_code), message, array);
      }
      if(message) (*env)->DeleteLocalRef(env, message);
      if(array) (*env)->DeleteLocalRef(env, array);
      if(!result) result = invalid_argument(env);
    }
  }
  free(op);
  return result;
}

static jobject native_render_filmic_mask(JNIEnv *env, jclass type, jlong handle, jint priority, jstring output,
                                         jint max_dimension)
{
  (void)type;
  char *path = copy_string(env, output);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    if(!path || max_dimension < 0) result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      dd_status status = dd_host_render_filmic_mask((dd_image_handle)handle, (int32_t)priority, path,
                                                    (uint32_t)max_dimension, &error);
      result = make_result(env, status, &error, 0);
    }
  }
  free(path);
  return result;
}

static jobject native_write_sidecar(JNIEnv *env, jclass type, jlong handle, jstring staging_path)
{
  (void)type;
  char *path = copy_string(env, staging_path);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    if(!path) result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      dd_status status = dd_host_write_sidecar((dd_image_handle)handle, path, &error);
      result = make_result(env, status, &error, 0);
    }
  }
  free(path);
  return result;
}

static jstring native_blending_ops(JNIEnv *env, jclass type, jlong handle)
{
  (void)type;
  if(!(*env)->ExceptionCheck(env) && handle)
  {
    char buffer[2048];
    dd_error error = { 0 };
    dd_status status = dd_host_blending_operations((dd_image_handle)handle, buffer, sizeof(buffer), &error);
    if(status != DD_OK) return NULL;
    return (*env)->NewStringUTF(env, buffer);
  }
  return NULL;
}
/* protocol 23: dd_host_image_options' key=value lines, or null when the query failed */
static jstring native_image_options(JNIEnv *env, jclass type, jlong handle)
{
  (void)type;
  if(!(*env)->ExceptionCheck(env) && handle)
  {
    char buffer[1024];
    dd_error error = { 0 };
    dd_status status = dd_host_image_options((dd_image_handle)handle, buffer, sizeof(buffer), &error);
    if(status != DD_OK) return NULL;
    return (*env)->NewStringUTF(env, buffer);
  }
  return NULL;
}
static jobject native_set_workflow(JNIEnv *env, jclass type, jstring workflow)
{
  (void)type;
  char *value = copy_string(env, workflow);
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    if(!value) result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      dd_status status = dd_host_set_workflow(value, &error);
      result = make_result(env, status, &error, 0);
    }
  }
  free(value);
  return result;
}
static jobject native_close(JNIEnv *env, jclass type, jlong handle)
{
  (void)type;
  dd_error error = { 0 };
  dd_status status = dd_host_close((dd_image_handle)handle, &error);
  return make_result(env, status, &error, 0);
}

/* dd_host_embedded_preview (protocol 22): the JPEG goes to [output], the orientation (0..8) is the value. */
static jobject native_embedded_preview(JNIEnv *env, jclass type, jstring raw, jstring output)
{
  (void)type;
  char *strings[2] = { copy_string(env, raw), copy_string(env, output) };
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    if(!strings[0] || !strings[1]) result = invalid_argument(env);
    else
    {
      dd_error error = { 0 };
      int32_t orientation = 0;
      dd_status status = dd_host_embedded_preview(strings[0], strings[1], &orientation, &error);
      result = value_result(env, status, &error, (double)orientation);
    }
  }
  free_all(strings, 2);
  return result;
}

static jobject native_shutdown(JNIEnv *env, jclass type)
{
  (void)type;
  dd_error error = { 0 };
  dd_status status = dd_host_shutdown(&error);
  return make_result(env, status, &error, 0);
}

#define EXPORT_MAX_SETTINGS 16

static jobject native_export(JNIEnv *env, jclass type, jlong handle, jstring output, jstring format,
                             jobjectArray keys, jobjectArray values, jint max_width, jint max_height,
                             jboolean is_scaling, jdouble scale_factor, jboolean upscale, jboolean high_quality,
                             jint icc_type, jint icc_intent, jstring pattern)
{
  (void)type;
  const jsize count = keys ? (*env)->GetArrayLength(env, keys) : 0;
  if(!values || count != (*env)->GetArrayLength(env, values) || count > EXPORT_MAX_SETTINGS || max_width < 0
     || max_height < 0)
    return invalid_argument(env);
  /* strings: output, format, pattern, then the key/value pairs */
  char *strings[3 + 2 * EXPORT_MAX_SETTINGS] = { NULL };
  int used = 3;
  strings[0] = copy_string(env, output);
  if(!(*env)->ExceptionCheck(env)) strings[1] = copy_string(env, format);
  if(!(*env)->ExceptionCheck(env)) strings[2] = copy_string(env, pattern);
  dd_export_setting settings[EXPORT_MAX_SETTINGS];
  int missing = !strings[0] || !strings[1] || !strings[2];
  for(jsize i = 0; i < count && !(*env)->ExceptionCheck(env); ++i)
  {
    jstring key = (jstring)(*env)->GetObjectArrayElement(env, keys, i);
    jstring value = key ? (jstring)(*env)->GetObjectArrayElement(env, values, i) : NULL;
    if(!(*env)->ExceptionCheck(env))
    {
      strings[used++] = copy_string(env, key);
      strings[used++] = copy_string(env, value);
      settings[i].key = strings[used - 2];
      settings[i].value = strings[used - 1];
      if(!settings[i].key || !settings[i].value) missing = 1;
    }
    if(key) (*env)->DeleteLocalRef(env, key);
    if(value) (*env)->DeleteLocalRef(env, value);
  }
  jobject result = NULL;
  if(!(*env)->ExceptionCheck(env))
  {
    if(missing) result = invalid_argument(env);
    else
    {
      dd_export_options options = {
        .struct_size = sizeof(dd_export_options),
        .format = strings[1],
        .settings = settings,
        .setting_count = (uint32_t)count,
        .max_width = (uint32_t)max_width,
        .max_height = (uint32_t)max_height,
        .is_scaling = is_scaling ? 1 : 0,
        .scale_factor = scale_factor,
        .upscale = upscale ? 1 : 0,
        .high_quality = high_quality ? 1 : 0,
        .icc_type = icc_type,
        .icc_intent = icc_intent,
        .pattern = strings[2],
      };
      dd_error error = { 0 };
      char name[4096];
      dd_status status = dd_host_export((dd_image_handle)handle, strings[0], &options, name, sizeof(name), &error);
      jstring message = (*env)->NewStringUTF(env, status == DD_OK ? "" : error.message);
      jstring output_name = message ? (*env)->NewStringUTF(env, status == DD_OK ? name : "") : NULL;
      if(output_name)
        result = (*env)->NewObject(env, result_class, named_result_constructor, (jint)status,
                                   (jint)(status == DD_OK ? DD_STAGE_NONE : error.stage),
                                   (jint)(status == DD_OK ? 0 : error.native_code), message, (jlong)0, output_name);
      if(message) (*env)->DeleteLocalRef(env, message);
      if(output_name) (*env)->DeleteLocalRef(env, output_name);
    }
  }
  free_all(strings, used);
  return result;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved)
{
  (void)reserved;
  JNIEnv *env = NULL;
  if((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  redirect_output();
  jclass local_result = (*env)->FindClass(env, DROIDTABLE_NATIVE_RESULT_CLASS);
  jclass local_lens_result = (*env)->FindClass(env, DROIDTABLE_NATIVE_LENS_RESULT_CLASS);
  jclass local_value_result = (*env)->FindClass(env, DROIDTABLE_NATIVE_VALUE_RESULT_CLASS);
  jclass local_floats_result = (*env)->FindClass(env, DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS);
  jclass engine = (*env)->FindClass(env, DROIDTABLE_NATIVE_ENGINE_CLASS);
  if(!local_result || !local_lens_result || !local_value_result || !local_floats_result || !engine) return JNI_ERR;
  result_class = (*env)->NewGlobalRef(env, local_result);
  lens_result_class = (*env)->NewGlobalRef(env, local_lens_result);
  value_result_class = (*env)->NewGlobalRef(env, local_value_result);
  floats_result_class = (*env)->NewGlobalRef(env, local_floats_result);
  result_constructor = (*env)->GetMethodID(env, result_class, "<init>", "(IIILjava/lang/String;J)V");
  named_result_constructor = (*env)->GetMethodID(env, result_class, "<init>", "(IIILjava/lang/String;JLjava/lang/String;)V");
  lens_result_constructor = (*env)->GetMethodID(env, lens_result_class, "<init>", "(IIILjava/lang/String;Z[B)V");
  value_result_constructor = (*env)->GetMethodID(env, value_result_class, "<init>", "(IIILjava/lang/String;D)V");
  floats_result_constructor = (*env)->GetMethodID(env, floats_result_class, "<init>", "(IIILjava/lang/String;[F)V");
  if(!result_class || !result_constructor || !named_result_constructor || !lens_result_class || !lens_result_constructor
     || !value_result_class || !value_result_constructor || !floats_result_class || !floats_result_constructor)
    return JNI_ERR;

  const char *result = "L" DROIDTABLE_NATIVE_RESULT_CLASS ";";
  char initialize_signature[160], open_signature[160], render_signature[160], close_signature[160],
      shutdown_signature[160], set_params_signature[160], set_mask_signature[200], write_sidecar_signature[160],
      export_signature[200], workflow_signature[160], lens_defaults_signature[160], exposure_auto_signature[160],
      color_balance_auto_signature[160], hue_auto_signature[160], mask_geometry_signature[160],
      module_geometry_signature[160], render_mask_signature[200], blending_ops_signature[160],
      agx_pick_signature[160], effective_exposure_signature[160], module_defaults_signature[160],
      pick_stats_signature[160], render_filmic_mask_signature[160], set_focus_signature[160],
      focus_frame_signature[160], render_region_signature[160], render_retouch_scale_signature[160], preview_full_size_signature[160],
      embedded_preview_signature[160], ashift_points_signature[160], ashift_input_signature[160];
  snprintf(initialize_signature, sizeof(initialize_signature),
           "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)%s", result);
  snprintf(open_signature, sizeof(open_signature), "(Ljava/lang/String;Ljava/lang/String;)%s", result);
  snprintf(render_signature, sizeof(render_signature), "(JLjava/lang/String;I)%s", result);
  snprintf(close_signature, sizeof(close_signature), "(J)%s", result);
  snprintf(workflow_signature, sizeof(workflow_signature), "(Ljava/lang/String;)%s", result);
  snprintf(shutdown_signature, sizeof(shutdown_signature), "()%s", result);
  snprintf(set_params_signature, sizeof(set_params_signature), "(JLjava/lang/String;I[BZLjava/lang/String;)%s", result);
  snprintf(set_mask_signature, sizeof(set_mask_signature), "(JLjava/lang/String;I[BZLjava/lang/String;[B[B)%s", result);
  snprintf(write_sidecar_signature, sizeof(write_sidecar_signature), "(JLjava/lang/String;)%s", result);
  snprintf(export_signature, sizeof(export_signature),
           "(JLjava/lang/String;Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;IIZDZZIILjava/lang/String;)%s", result);
  snprintf(lens_defaults_signature, sizeof(lens_defaults_signature),
           "(J)L%s;", DROIDTABLE_NATIVE_LENS_RESULT_CLASS);
  snprintf(exposure_auto_signature, sizeof(exposure_auto_signature),
           "(J[DD)L%s;", DROIDTABLE_NATIVE_VALUE_RESULT_CLASS);
  snprintf(color_balance_auto_signature, sizeof(color_balance_auto_signature),
           "(J[DI)L%s;", DROIDTABLE_NATIVE_VALUE_RESULT_CLASS);
  snprintf(hue_auto_signature, sizeof(hue_auto_signature),
           "(J[D)L%s;", DROIDTABLE_NATIVE_VALUE_RESULT_CLASS);
  snprintf(agx_pick_signature, sizeof(agx_pick_signature),
           "(J[DII)L%s;", DROIDTABLE_NATIVE_VALUE_RESULT_CLASS);
  snprintf(effective_exposure_signature, sizeof(effective_exposure_signature),
           "(J)L%s;", DROIDTABLE_NATIVE_VALUE_RESULT_CLASS);
  snprintf(module_defaults_signature, sizeof(module_defaults_signature),
           "(JLjava/lang/String;I)L%s;", DROIDTABLE_NATIVE_LENS_RESULT_CLASS);
  snprintf(pick_stats_signature, sizeof(pick_stats_signature),
           "(JLjava/lang/String;I[D)L%s;", DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS);
  snprintf(render_filmic_mask_signature, sizeof(render_filmic_mask_signature), "(JILjava/lang/String;I)%s", result);
  snprintf(mask_geometry_signature, sizeof(mask_geometry_signature),
           "(JI)L%s;", DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS);
  snprintf(module_geometry_signature, sizeof(module_geometry_signature),
           "(JLjava/lang/String;II)L%s;", DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS);
  snprintf(render_mask_signature, sizeof(render_mask_signature),
           "(JLjava/lang/String;ILjava/lang/String;II)%s", result);
  snprintf(blending_ops_signature, sizeof(blending_ops_signature), "(J)Ljava/lang/String;");
  snprintf(set_focus_signature, sizeof(set_focus_signature), "(JLjava/lang/String;I)%s", result);
  snprintf(focus_frame_signature, sizeof(focus_frame_signature), "(J)L%s;", DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS);
  snprintf(render_region_signature, sizeof(render_region_signature), "(JLjava/lang/String;IFFFFI)L%s;",
           DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS);
  snprintf(render_retouch_scale_signature, sizeof(render_retouch_scale_signature), "(JIZLjava/lang/String;I)L%s;",
           DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS);
  snprintf(preview_full_size_signature, sizeof(preview_full_size_signature), "(J)L%s;", DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS);
  snprintf(embedded_preview_signature, sizeof(embedded_preview_signature), "(Ljava/lang/String;Ljava/lang/String;)L%s;",
           DROIDTABLE_NATIVE_VALUE_RESULT_CLASS);
  snprintf(ashift_points_signature, sizeof(ashift_points_signature), "(JII[F)L%s;", DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS);
  snprintf(ashift_input_signature, sizeof(ashift_input_signature), "(JILjava/lang/String;)L%s;",
           DROIDTABLE_NATIVE_FLOATS_RESULT_CLASS);
  const JNINativeMethod methods[] = {
    { "initialize", initialize_signature, (void *)native_initialize },
    { "open", open_signature, (void *)native_open },
    { "render", render_signature, (void *)native_render },
    { "renderPreview", render_signature, (void *)native_render_preview },
    { "renderMask", render_mask_signature, (void *)native_render_mask },
    { "blendingOps", blending_ops_signature, (void *)native_blending_ops },
    { "imageOptions", blending_ops_signature, (void *)native_image_options },
    { "setModuleParams", set_params_signature, (void *)native_set_module_params },
    { "setModuleMask", set_mask_signature, (void *)native_set_module_mask },
    { "writeSidecar", write_sidecar_signature, (void *)native_write_sidecar },
    { "setWorkflow", workflow_signature, (void *)native_set_workflow },
    { "lensDefaults", lens_defaults_signature, (void *)native_lens_defaults },
    { "exposureAuto", exposure_auto_signature, (void *)native_exposure_auto },
    { "colorBalanceAuto", color_balance_auto_signature, (void *)native_color_balance_auto },
    { "hueAuto", hue_auto_signature, (void *)native_hue_auto },
    { "agxPick", agx_pick_signature, (void *)native_agx_pick },
    { "effectiveExposure", effective_exposure_signature, (void *)native_effective_exposure },
    { "moduleDefaults", module_defaults_signature, (void *)native_module_defaults },
    { "pickStats", pick_stats_signature, (void *)native_pick_stats },
    { "renderFilmicMask", render_filmic_mask_signature, (void *)native_render_filmic_mask },
    { "maskGeometry", mask_geometry_signature, (void *)native_mask_geometry },
    { "moduleGeometry", module_geometry_signature, (void *)native_module_geometry },
    { "setFocus", set_focus_signature, (void *)native_set_focus },
    { "focusFrame", focus_frame_signature, (void *)native_focus_frame },
    { "renderRegion", render_region_signature, (void *)native_render_region },
    { "renderRetouchScale", render_retouch_scale_signature, (void *)native_render_retouch_scale },
    { "previewFullSize", preview_full_size_signature, (void *)native_preview_full_size },
    { "embeddedPreview", embedded_preview_signature, (void *)native_embedded_preview },
    { "ashiftPoints", ashift_points_signature, (void *)native_ashift_points },
    { "ashiftInput", ashift_input_signature, (void *)native_ashift_input },
    { "close", close_signature, (void *)native_close },
    { "shutdown", shutdown_signature, (void *)native_shutdown },
    { "export", export_signature, (void *)native_export },
  };
  if((*env)->RegisterNatives(env, engine, methods, sizeof(methods) / sizeof(methods[0])) != JNI_OK) return JNI_ERR;
  return JNI_VERSION_1_6;
}
