#include "test_support.hpp"

#include "accel/choose.hpp"

using namespace swbh;
using namespace swbh::accel;

namespace {

win::Adapter gpu(std::uint32_t vendor, const char* name, bool integrated = false) {
    win::Adapter a;
    a.vendor_id = vendor;
    a.description = name;
    a.integrated = integrated;
    a.dedicated_memory = integrated ? 128ull << 20 : 12ull << 30;
    return a;
}

win::Adapter npu(std::uint32_t vendor, const char* name) {
    win::Adapter a;
    a.vendor_id = vendor;
    a.description = name;
    a.npu = true;
    return a;
}

Facts facts(std::vector<win::Adapter> adapters, std::vector<std::pair<std::string, components::State>> comps = {}) {
    Facts f;
    f.adapters = std::move(adapters);
    f.components = std::move(comps);
    return f;
}

}  // namespace

TEST_CASE("Rechenweg: Schlüssel hin und zurück") {
    for (std::string_view key : kPreferenceKeys) {
        const auto p = preference_from_key(key);
        REQUIRE(p.has_value());
        CHECK(preference_key(*p) == key);
        CHECK_FALSE(preference_title(*p).empty());
    }
    CHECK_FALSE(preference_from_key("npu").has_value());
    CHECK_FALSE(preference_from_key("").has_value());
}

TEST_CASE("Rechenweg automatisch: CUDA nur mit Komponente UND NVIDIA-Karte, sonst Vulkan") {
    const auto installed = components::State::Installed;
    // Ohne Komponente: Vulkan wie bisher.
    Plan p = choose(Preference::Auto, facts({gpu(win::kVendorNvidia, "RTX 4070 Ti")}));
    CHECK(p.backend == Backend::Vulkan);
    CHECK(p.component.empty());
    // Mit Komponente und NVIDIA-Karte: CUDA.
    p = choose(Preference::Auto, facts({gpu(win::kVendorNvidia, "RTX 4070 Ti")}, {{"cuda", installed}}));
    CHECK(p.backend == Backend::Cuda);
    CHECK(p.component == "cuda");
    // Komponente da, aber nur eine AMD-Karte (Rechner gewechselt): Vulkan.
    p = choose(Preference::Auto, facts({gpu(win::kVendorAmd, "RX 7900")}, {{"cuda", installed}}));
    CHECK(p.backend == Backend::Vulkan);
    // Veraltete Komponente (neue App, alter Kern): nicht laden, Vulkan.
    p = choose(Preference::Auto,
               facts({gpu(win::kVendorNvidia, "RTX 4070 Ti")}, {{"cuda", components::State::Outdated}}));
    CHECK(p.backend == Backend::Vulkan);
    // Automatisch nimmt nie NPU oder iGPU, auch wenn OpenVINO installiert ist (GPU-Pflicht bleibt Vorgabe).
    p = choose(Preference::Auto, facts({gpu(win::kVendorIntel, "UHD 630", true), npu(win::kVendorIntel, "AI Boost")},
                                       {{"openvino", installed}, {"sycl", installed}}));
    CHECK(p.backend == Backend::Vulkan);
    CHECK_FALSE(p.allow_integrated);
}

TEST_CASE("Rechenweg ausdrücklich: Komponente fehlt → Vulkan mit Hinweis") {
    const Plan p = choose(Preference::Cuda, facts({gpu(win::kVendorNvidia, "RTX")}));
    CHECK(p.backend == Backend::Vulkan);
    REQUIRE(p.notes.size() == 1);
    CHECK(p.notes[0].find("CUDA ist nicht installiert") != std::string::npos);
}

TEST_CASE("Rechenweg NPU und Intel-Grafik über OpenVINO") {
    const auto installed = components::State::Installed;
    Plan p = choose(Preference::OpenVinoNpu, facts({npu(win::kVendorIntel, "Intel(R) AI Boost")},
                                                   {{"openvino", installed}}));
    CHECK(p.backend == Backend::OpenVino);
    CHECK(p.openvino_device == "NPU");
    CHECK(p.allow_integrated);
    CHECK(p.notes.empty());
    // Ohne erkannte NPU NICHT laden: OpenVINO fiele still auf den Prozessor zurück (gemessen 1,4 Token/s).
    p = choose(Preference::OpenVinoNpu, facts({gpu(win::kVendorIntel, "UHD 630", true)}, {{"openvino", installed}}));
    CHECK(p.backend == Backend::Vulkan);
    CHECK(p.component.empty());
    REQUIRE(p.notes.size() == 1);
    CHECK(p.notes[0].find("Keine NPU erkannt") != std::string::npos);
    p = choose(Preference::OpenVinoGpu, facts({gpu(win::kVendorIntel, "UHD 630", true)}, {{"openvino", installed}}));
    CHECK(p.backend == Backend::OpenVino);
    CHECK(p.openvino_device == "GPU");
    // Intel-Grafik ausgewählt, aber nur eine NVIDIA-Karte im Rechner → Vulkan statt CPU-Rückfall.
    p = choose(Preference::OpenVinoGpu, facts({gpu(win::kVendorNvidia, "RTX")}, {{"openvino", installed}}));
    CHECK(p.backend == Backend::Vulkan);
    CHECK(p.notes[0].find("Keine Intel-Grafik") != std::string::npos);
    // Fehlt OpenVINO, gibt es kein OpenVINO-Ziel und keine iGPU.
    p = choose(Preference::OpenVinoGpu, facts({gpu(win::kVendorIntel, "UHD 630", true)}));
    CHECK(p.backend == Backend::Vulkan);
    CHECK(p.openvino_device.empty());
    CHECK_FALSE(p.allow_integrated);
}

TEST_CASE("Rechenweg ROCm braucht das AMD HIP SDK") {
    Facts f = facts({gpu(win::kVendorAmd, "RX 7900")}, {{"rocm", components::State::Installed}});
    Plan p = choose(Preference::Rocm, f);
    CHECK(p.backend == Backend::Vulkan);
    CHECK(p.notes.back().find("HIP SDK") != std::string::npos);
    f.hip_sdk = true;
    p = choose(Preference::Rocm, f);
    CHECK(p.backend == Backend::Rocm);
}

TEST_CASE("Empfehlungen je Gerät") {
    const auto rec = recommendations(facts({gpu(win::kVendorNvidia, "NVIDIA GeForce RTX 4070 Ti"),
                                            gpu(win::kVendorIntel, "Intel(R) UHD Graphics 630", true),
                                            npu(win::kVendorIntel, "Intel(R) AI Boost"),
                                            npu(win::kVendorAmd, "AMD IPU Device")}));
    REQUIRE(rec.size() == 4);
    CHECK(rec[0].find("CUDA bringt") != std::string::npos);
    CHECK(rec[0].find("12,0 GB") != std::string::npos);
    CHECK(rec[1].find("integriert") != std::string::npos);
    CHECK(rec[2].find("OpenVINO") != std::string::npos);
    CHECK(rec[3].find("keinen llama.cpp-Kern") != std::string::npos);
    CHECK(recommendations(facts({})).size() == 1);
}

TEST_CASE("Whisper-Ordnungszahl über alle GPU-Geräte") {
    // whisper zählt GPU und IGPU über die ganze Registry: Mit CUDA und Vulkan geladen steht die RTX zweimal da.
    const std::vector<std::string> names = {"Vulkan0", "Vulkan1", "CUDA0"};
    CHECK(ordinal_from_names(names, "CUDA0") == 2);
    CHECK(ordinal_from_names(names, "Vulkan0") == 0);
    CHECK(ordinal_from_names(names, "OpenVINO0") == -1);
    CHECK(ordinal_from_names(names, "") == -1);
}
