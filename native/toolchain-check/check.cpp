// SPDX-License-Identifier: GPL-3.0-or-later
#include "check.h"

#include <omp.h>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

extern "C" int dd_check_openmp_threads(void)
{
  int threads = 0;
#pragma omp parallel
  {
#pragma omp single
    threads = omp_get_num_threads();
  }
  return threads;
}

extern "C" double dd_check_openmp_sum(int n)
{
  double sum = 0.0;
#pragma omp parallel for reduction(+ : sum) schedule(static)
  for(int i = 1; i <= n; i++) sum += 1.0 / ((double)i * (double)i);
  return sum;
}

extern "C" int dd_check_cpp_runtime(void)
{
  // exceptions across a library boundary and std::thread through libc++_shared
  try
  {
    throw std::runtime_error("darkdroid");
  }
  catch(const std::exception &e)
  {
    if(std::string(e.what()) != "darkdroid") return 0;
  }
  std::vector<int> values(4, 0);
  std::vector<std::thread> workers;
  for(int i = 0; i < 4; i++) workers.emplace_back([&values, i] { values[i] = i + 1; });
  for(auto &w : workers) w.join();
  return values[0] + values[1] + values[2] + values[3] == 10;
}
