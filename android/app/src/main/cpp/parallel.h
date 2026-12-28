#pragma once
#include <algorithm>
#include <thread>
#include <vector>

namespace film {
/** Runs body(begin, end) over [0, count) on several threads. body must not throw. */
template <class Body> void parallelFor(int count, const Body &body) {
  const int threads = std::max(1, std::min({int(std::thread::hardware_concurrency()), 8, count / 16}));
  if (threads == 1) { body(0, count); return; }
  std::vector<std::thread> pool;
  for (int t = 1; t < threads; t++)
    pool.emplace_back([&, t] { body(int(int64_t(count) * t / threads), int(int64_t(count) * (t + 1) / threads)); });
  body(0, count / threads);
  for (auto &thread : pool) thread.join();
}
}
