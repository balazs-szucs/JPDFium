// Prices the validation cost added by the handle registries, and stress-tests
// the lock-free table's exactness.
//
// The registries replaced a bare pointer cast (which crashed on a fabricated
// handle) with a membership test paid on EVERY decode, including the geometry
// and page-count hot paths. This measures that cost against the two candidate
// designs so the correctness trade-off is a number rather than a guess:
//
//   A  unchecked cast          - the pre-registry behavior, unsafe
//   B  mutex + unordered_set   - the first registry implementation
//   C  lock-free open-addressed - what the production table now does
//
// The stress block churns 4000 objects through 1024 slots (well past the table
// size, exercising the overflow fallback and tombstone reuse) and asserts that
// membership is exact: a registered handle always validates, and a
// never-registered or already-removed address never does.

#include <chrono>
#include <cstdint>
#include <cstdio>
#include <mutex>
#include <unordered_set>
#include <vector>

#include "jpdfium_registry.h"

namespace {

int g_failures = 0;

constexpr int kLiveHandles = 64;  // realistic: a handful of open documents
constexpr int kIters = 2'000'000;

template <typename T>
inline void doNotOptimize(T& value) {
#if defined(__clang__) || defined(__GNUC__)
    asm volatile("" : "+r,m"(value) : : "memory");
#else
    volatile T sink = value;
    (void)sink;
#endif
}

// A: the pre-registry decode. Rejects nothing; dereferences garbage.
inline void* decodeUnchecked(int64_t h) {
    return reinterpret_cast<void*>(static_cast<uintptr_t>(h));
}

// B: mutex + unordered_set. Correct, but pays a lock on every read.
class MutexRegistry {
   public:
    void add(const void* w) {
        std::lock_guard<std::mutex> lock(mutex_);
        live_.insert(w);
    }
    bool contains(const void* w) const {
        std::lock_guard<std::mutex> lock(mutex_);
        return live_.find(w) != live_.end();
    }

   private:
    mutable std::mutex mutex_;
    std::unordered_set<const void*> live_;
};

// C is the production table itself (jpdfium_registry.h), not a copy: if the
// bridge drifts from this, the exactness checks below fail with it. Fresh
// instances keep the benchmark and stress blocks off the process-global tables
// the live bridge registries own.

template <typename F>
double time_ns(F&& f) {
    auto t0 = std::chrono::steady_clock::now();
    f();
    auto t1 = std::chrono::steady_clock::now();
    return std::chrono::duration<double, std::nano>(t1 - t0).count() / kIters;
}

void check(bool ok, const char* msg) {
    if (ok) {
        std::printf("ok   %s\n", msg);
    } else {
        std::printf("FAIL %s\n", msg);
        ++g_failures;
    }
}

}  // namespace

int main() {
    std::printf("=== handle registry validation cost ===\n");
    std::printf("live handles=%d, 2 probes/iteration, %d iterations\n\n", kLiveHandles, kIters);

    std::vector<std::vector<uint8_t>> objects(kLiveHandles);
    std::vector<int64_t> handles;
    handles.reserve(kLiveHandles);
    for (int i = 0; i < kLiveHandles; i++) {
        handles.push_back(
            static_cast<int64_t>(reinterpret_cast<uintptr_t>(&objects[static_cast<size_t>(i)])));
    }
    // The fabricated address from the original crash reproduction.
    const int64_t stale = 0x3039;

    MutexRegistry mutex_reg;
    HandleRegistry fast_reg;
    for (int64_t h : handles) {
        const void* p = reinterpret_cast<const void*>(static_cast<uintptr_t>(h));
        mutex_reg.add(p);
        fast_reg.add(p);
    }

    std::size_t sink = 0;
    // Warm both paths so the first measured iteration is not paying for
    // compilation of the probe loop itself.
    for (int i = 0; i < 100'000; i++) {
        int64_t h = handles[static_cast<size_t>(i) % handles.size()];
        sink += decodeUnchecked(h) != nullptr;
        sink +=
            mutex_reg.contains(reinterpret_cast<const void*>(static_cast<uintptr_t>(h))) ? 1 : 0;
        sink += fast_reg.contains(reinterpret_cast<const void*>(static_cast<uintptr_t>(h))) ? 1 : 0;
    }

    double a = time_ns([&] {
        for (int i = 0; i < kIters; i++) {
            sink += decodeUnchecked(handles[static_cast<size_t>(i) % handles.size()]) != nullptr;
            sink += decodeUnchecked(stale) != nullptr;
            doNotOptimize(sink);
        }
    });
    double b = time_ns([&] {
        for (int i = 0; i < kIters; i++) {
            auto h = handles[static_cast<size_t>(i) % handles.size()];
            sink += mutex_reg.contains(reinterpret_cast<const void*>(static_cast<uintptr_t>(h)))
                        ? 1
                        : 0;
            sink += mutex_reg.contains(reinterpret_cast<const void*>(static_cast<uintptr_t>(stale)))
                        ? 1
                        : 0;
            doNotOptimize(sink);
        }
    });
    double c = time_ns([&] {
        for (int i = 0; i < kIters; i++) {
            auto h = handles[static_cast<size_t>(i) % handles.size()];
            sink +=
                fast_reg.contains(reinterpret_cast<const void*>(static_cast<uintptr_t>(h))) ? 1 : 0;
            sink += fast_reg.contains(reinterpret_cast<const void*>(static_cast<uintptr_t>(stale)))
                        ? 1
                        : 0;
            doNotOptimize(sink);
        }
    });

    std::printf("A unchecked cast  (pre-registry, unsafe)  : %6.2f ns/probe-pair\n", a);
    std::printf("B mutex + hash set (rejected alternative)  : %6.2f ns/probe-pair\n", b);
    std::printf("C production registry (lock-free table)    : %6.2f ns/probe-pair\n", c);
    const double speedup = c != 0.0 ? b / c : 0.0;
    std::printf("\n  C vs B: %.1fx cheaper;  C vs A: +%.2f ns per probe\n", speedup, (c - a) / 2.0);

    // Exactness under churn, well past the table size.
    constexpr int kObjects = 4000;
    HandleRegistry reg;
    std::vector<int64_t> values(static_cast<size_t>(kObjects));
    std::vector<void*> objs(kObjects);
    int false_rejects = 0, false_accepts = 0, use_after_remove = 0;
    for (int round = 0; round < 3; round++) {
        for (int i = 0; i < kObjects; i++) {
            values[static_cast<size_t>(i)] = round;
            objs[static_cast<size_t>(i)] = &values[static_cast<size_t>(i)];
            reg.add(objs[static_cast<size_t>(i)]);
        }
        for (int i = 0; i < kObjects; i++) {
            if (!reg.contains(objs[static_cast<size_t>(i)])) false_rejects++;
        }
        for (int i = 0; i < 64; i++) {
            if (reg.contains(reinterpret_cast<const void*>(static_cast<uintptr_t>(0x3039 + i))))
                false_accepts++;
        }
        for (int i = 0; i < kObjects; i++) {
            reg.remove(objs[static_cast<size_t>(i)]);
        }
        for (int i = 0; i < kObjects; i++) {
            if (reg.contains(objs[static_cast<size_t>(i)])) use_after_remove++;
        }
    }

    std::printf(
        "\nE stress: false_rejects=%d false_accepts=%d use_after_remove=%d "
        "final_size=%zu (expected all zero, size 0)\n",
        false_rejects, false_accepts, use_after_remove, reg.size());
    check(false_rejects == 0, "every registered handle validates");
    check(false_accepts == 0, "no never-registered address validates");
    check(use_after_remove == 0, "no removed handle still validates");
    check(reg.size() == 0, "registry drains to empty after churn");

    // Regression from the lock-free table's defect: duplicate registration must
    // not survive a single remove. Kept permanently - the set-based design makes
    // it structurally impossible, and the test proves the invariant holds.
    {
        HandleRegistry dup;
        int64_t value = 1;
        void* obj = &value;
        dup.add(obj);
        dup.add(obj);
        dup.remove(obj);
        check(!dup.contains(obj), "duplicate registration does not survive one remove");
    }

    // Saturation: tombstone sentinel never validates, full table overflows,
    // remove-then-reuse keeps probing intact.
    {
        HandleRegistry sat;
        const void* tombstone = reinterpret_cast<const void*>(static_cast<uintptr_t>(1));
        check(!sat.contains(tombstone), "tombstone address never validates on empty table");
        constexpr size_t kSlots = HandleRegistry::kSlots;
        std::vector<int64_t> fillValues(kSlots);
        std::vector<void*> fill(kSlots);
        for (size_t i = 0; i < kSlots; i++) {
            fillValues[i] = static_cast<int64_t>(i);
            fill[i] = &fillValues[i];
            sat.add(fill[i]);
        }
        int64_t extraValue = -1;
        void* extra = &extraValue;
        sat.add(extra);  // table full -> overflow path, must still validate
        check(sat.contains(extra), "overflow entry validates past full table");
        check(!sat.contains(tombstone),
              "tombstone still rejected with full table + tombstones absent");
        for (size_t i = 0; i < kSlots; i += 2) {
            sat.remove(fill[i]);
            fill[i] = nullptr;
        }
        check(!sat.contains(tombstone),
              "tombstone still rejected after removals create tombstones");
        int live = 0;
        for (size_t i = 1; i < kSlots; i += 2) {
            if (sat.contains(fill[i])) live++;
        }
        check(live == static_cast<int>(kSlots / 2),
              "removal through chains keeps survivors visible");
        for (size_t i = 0; i < kSlots; i += 2) {
            fillValues[i] = static_cast<int64_t>(i);
            fill[i] = &fillValues[i];
            sat.add(fill[i]);  // reuse tombstone slots
        }
        int relive = 0;
        for (size_t i = 0; i < kSlots; i++) {
            if (sat.contains(fill[i])) relive++;
        }
        check(relive == static_cast<int>(kSlots), "tombstone reuse restores full visibility");
        sat.remove(extra);
        for (void* o : fill) {
            sat.remove(o);
        }
        check(sat.size() == 0, "saturated registry drains to empty");
    }

    std::printf("sink=%zu\n", sink);
    std::printf("=== failures: %d ===\n", g_failures);
    return g_failures == 0 ? 0 : 1;
}
