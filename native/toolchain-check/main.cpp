// SPDX-License-Identifier: GPL-3.0-or-later
#include "check.h"

#include <android/api-level.h>
#include <sys/utsname.h>
#include <unistd.h>
#include <cmath>
#include <cstdio>
#include <thread>

int main()
{
  struct utsname u;
  uname(&u);
  const int threads = dd_check_openmp_threads();
  const double sum = dd_check_openmp_sum(10000000);
  const bool runtime = dd_check_cpp_runtime() == 1;
  const bool sum_ok = std::fabs(sum - M_PI * M_PI / 6.0) < 1e-6;
  std::printf("machine=%s\n", u.machine);
  std::printf("device_api=%d build_api=%d\n", android_get_device_api_level(), __ANDROID_API__);
  std::printf("page_size=%ld\n", sysconf(_SC_PAGESIZE));
  std::printf("hardware_threads=%u openmp_threads=%d\n", std::thread::hardware_concurrency(), threads);
  std::printf("openmp_sum=%.12f ok=%d\n", sum, sum_ok);
  std::printf("cpp_runtime_ok=%d\n", runtime);
  const bool ok = runtime && sum_ok && threads >= 1;
  std::printf("RESULT=%s\n", ok ? "PASS" : "FAIL");
  return ok ? 0 : 1;
}
