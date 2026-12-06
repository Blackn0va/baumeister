// Eingebetteter Komponentenkatalog: CUDA (NVIDIA-Zustimmungspflicht), seit 2026-12-06 auch OpenVINO, SYCL und ROCm –
// Prüfsummen aus kraken, für die drei neuen hier am 2026-12-06 je Archiv und Datei nachgemessen.

#include "test_support.hpp"

#include "components/catalog.hpp"

TEST_CASE("Komponenten: Katalog enthält CUDA b10900 mit Zustimmungspflicht und geprüften Dateien") {
    const auto& cat = swbh::components::builtin_catalog();
    CHECK(cat.tag == "b10900");
    REQUIRE(cat.items.size() == 4);
    const auto* cuda = cat.find("cuda");
    REQUIRE(cuda != nullptr);
    CHECK(cuda->backend == "CUDA");
    CHECK(cuda->dll == "ggml-cuda.dll");
    CHECK(cuda->terms == "nvidia-cuda");  // ohne Zustimmung kein Laden
    CHECK(cuda->terms_url.starts_with("https://docs.nvidia.com/"));
    REQUIRE(cuda->archives.size() == 2);
    std::size_t files = 0;
    for (const auto& a : cuda->archives) {
        CHECK(a.url.starts_with("https://github.com/ggml-org/llama.cpp/releases/download/b10900/"));
        CHECK(a.sha256.size() == 64);
        files += a.extract.size();
    }
    CHECK(files == 4);  // ggml-cuda, cudart, cublas, cublasLt
    CHECK(cuda->download_size() == 149706788ull + 390970417ull);
}

TEST_CASE("Komponenten: NPU, Intel und AMD als Kerne ohne Zustimmungspflicht, ROCm nur mit HIP SDK") {
    const auto& cat = swbh::components::builtin_catalog();
    struct Want {
        const char* id;
        const char* backend;
        const char* dll;
        const char* needs;
        std::uint64_t download;
        std::size_t files;
    };
    // Größen = GitHub-Digest der Release-Archive b10900, am 2026-12-06 geladen und mit SHA-256 bestätigt.
    for (const Want& w : {Want{"openvino", "OPENVINO", "ggml-openvino.dll", "", 80300376ull, 22},
                          Want{"sycl", "SYCL", "ggml-sycl.dll", "", 119781153ull, 20},
                          Want{"rocm", "ROCm", "ggml-hip.dll", "hip-sdk", 244151207ull, 4}}) {
        CAPTURE(w.id);
        const auto* c = cat.find(w.id);
        REQUIRE(c != nullptr);
        CHECK(c->backend == w.backend);  // = Registrierungsname in accel::reg_name
        CHECK(c->dll == w.dll);
        CHECK(c->terms.empty());
        CHECK(c->needs == w.needs);
        REQUIRE(c->archives.size() == 1);
        CHECK(c->download_size() == w.download);
        CHECK(c->archives[0].extract.size() == w.files);
    }
}
