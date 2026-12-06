# Modul accel – lädt die ggml-Rechenkerne (CPU-Variante, Vulkan, Komponenten CUDA/OpenVINO/SYCL/ROCm); übernommen
# aus kraken. Seit 2026-12-06 auch die Rechenweg-Wahl (choose): Vorher kannte der Host nur Vulkan und CUDA – NPU,
# Intel Arc/Xe und AMD ROCm fehlten für die Rechenknoten (Vertrag v014, AK-50).

# Namen der ausgelieferten CPU-Varianten (cmake/SwbhLlama.cmake): Nur diese werden bewertet und geladen.
list(JOIN SWBH_GGML_CPU_VARIANTS "," _cs_cpu_variants)

swbh_add_module(accel
    SOURCES
        runtime.hpp runtime.cpp
        choose.hpp choose.cpp
    PUBLIC_DEPS
        swbh::base swbh::win swbh::components
    PRIVATE_DEPS
        ggml ggml-base)
target_compile_definitions(swbh_accel PRIVATE "SWBH_GGML_CPU_VARIANTS=\"${_cs_cpu_variants}\"")
