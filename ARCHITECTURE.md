# NEX Architecture

NEX is an ARM64-first native orchestration and optimization layer for Android. Windows x86/x64 games still require Windows API compatibility (Wine/Proton) and instruction translation (Box64) where host and guest architectures differ.

## Subsystems
- Core: lifecycle, validated configuration, diagnostics, stable APIs.
- Execution adapter: Box64 integration; NEX does not duplicate its translator.
- Compatibility adapter: Wine/Proton selection, prefixes, process launch, dependency manifests.
- CPU policy: observable and reversible scheduling policies; no unsafe frequency forcing.
- Graphics: Vulkan capability detection, Mali-first validation, generic Vulkan fallback.
- Memory/resource tracking: NEX-owned allocations and resource lifetimes.
- Performance telemetry: frame time, CPU/GPU, memory, shader stutter, thermal behavior.
- Android bridge: JNI, lifecycle, storage, and input integration.

## Graphics policy
Query Vulkan properties and features at runtime. Never force Turnip on Mali or bundle unverified drivers. Prefer the device Vulkan driver and provide explicit capability checks.

## Performance policy
Measure reproducible baselines before tuning. Adaptive changes must be bounded, observable, reversible, and tested. Never disable Android thermal protections or claim FPS gains without comparative benchmarks.

## First milestone
A dependency-free C++20 core, configuration validation, lifecycle transitions, C ABI, and host tests. Android packaging and upstream runtime integrations follow later.
