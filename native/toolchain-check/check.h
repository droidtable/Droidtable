// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#ifdef __cplusplus
extern "C" {
#endif

int dd_check_openmp_threads(void);
double dd_check_openmp_sum(int n);
int dd_check_cpp_runtime(void);

#ifdef __cplusplus
}
#endif
