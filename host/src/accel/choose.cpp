#include "accel/choose.hpp"

#include <algorithm>

namespace swbh::accel {

namespace {

bool usable(components::State s) {
    // Veraltet oder beschädigt laden wir nicht: pin_files lehnte ohnehin ab (Fassung/Hash), so steht der Grund vorher
    // in der Oberfläche statt erst im Protokoll.
    return s == components::State::Installed;
}

std::string gb(std::uint64_t bytes) {
    const std::uint64_t tenths = (bytes * 10 + 512ull * 1024 * 1024) / (1024ull * 1024 * 1024);
    return std::to_string(tenths / 10) + "," + std::to_string(tenths % 10) + " GB";
}

}  // namespace

std::optional<Preference> preference_from_key(std::string_view key) {
    for (std::size_t i = 0; i < std::size(kPreferenceKeys); ++i) {
        if (kPreferenceKeys[i] == key) {
            return static_cast<Preference>(i);
        }
    }
    return std::nullopt;
}

std::string_view preference_key(Preference p) { return kPreferenceKeys[static_cast<std::size_t>(p)]; }

std::string preference_title(Preference p) {
    switch (p) {
        case Preference::Auto:
            return "Automatisch";
        case Preference::Vulkan:
            return "Vulkan (alle Grafikkarten)";
        case Preference::Cuda:
            return "CUDA (NVIDIA)";
        case Preference::OpenVinoNpu:
            return "NPU (Intel OpenVINO)";
        case Preference::OpenVinoGpu:
            return "Intel-Grafik (OpenVINO)";
        case Preference::Sycl:
            return "Intel Arc/Xe (SYCL)";
        case Preference::Rocm:
            return "AMD ROCm (experimentell)";
    }
    return {};
}

bool Facts::installed(std::string_view id) const {
    for (const auto& [cid, state] : components) {
        if (cid == id) {
            return usable(state);
        }
    }
    return false;
}

bool Facts::has_vendor_gpu(std::uint32_t vendor, bool dedicated_only) const {
    return std::any_of(adapters.begin(), adapters.end(), [&](const win::Adapter& a) {
        return !a.npu && a.vendor_id == vendor && (!dedicated_only || !a.integrated);
    });
}

bool Facts::has_npu() const {
    return std::any_of(adapters.begin(), adapters.end(), [](const win::Adapter& a) { return a.npu; });
}

Plan choose(Preference pref, const Facts& facts) {
    Plan plan;
    const auto component = [&](Backend b, const char* id, const char* missing) {
        if (facts.installed(id)) {
            plan.backend = b;
            plan.component = id;
        } else {
            plan.notes.push_back(missing);
        }
    };
    switch (pref) {
        case Preference::Auto:
            if (facts.installed("cuda") && facts.has_vendor_gpu(win::kVendorNvidia, true)) {
                plan.backend = Backend::Cuda;
                plan.component = "cuda";
            }
            break;
        case Preference::Vulkan:
            break;
        case Preference::Cuda:
            component(Backend::Cuda, "cuda", "CUDA ist nicht installiert – es rechnet Vulkan.");
            break;
        // OpenVINO fällt OHNE Meldung an den Aufrufer auf die CPU zurück, wenn das Ziel fehlt
        // (ggml-openvino-extra.cpp: „device … is not available, fallback to CPU“ nur als Warnung) – gemessen
        // 2026-10-14 auf dem i9-10850K: 1,4 Token/s statt ~80 über Vulkan. Deshalb vorher prüfen, ob es das Ziel gibt.
        case Preference::OpenVinoNpu:
            if (!facts.has_npu()) {
                plan.notes.push_back("Keine NPU erkannt – OpenVINO würde still auf dem Prozessor rechnen (etwa 1 "
                                     "Token/s). Es rechnet Vulkan.");
                break;
            }
            component(Backend::OpenVino, "openvino", "OpenVINO ist nicht installiert – es rechnet Vulkan.");
            plan.openvino_device = "NPU";
            plan.allow_integrated = true;
            break;
        case Preference::OpenVinoGpu:
            if (!facts.has_vendor_gpu(win::kVendorIntel, false)) {
                plan.notes.push_back("Keine Intel-Grafik erkannt – OpenVINO würde still auf dem Prozessor rechnen. "
                                     "Es rechnet Vulkan.");
                break;
            }
            component(Backend::OpenVino, "openvino", "OpenVINO ist nicht installiert – es rechnet Vulkan.");
            plan.openvino_device = "GPU";
            plan.allow_integrated = true;
            break;
        case Preference::Sycl:
            component(Backend::Sycl, "sycl", "SYCL ist nicht installiert – es rechnet Vulkan.");
            plan.allow_integrated = true;
            break;
        case Preference::Rocm:
            component(Backend::Rocm, "rocm", "ROCm ist nicht installiert – es rechnet Vulkan.");
            if (!plan.component.empty() && !facts.hip_sdk) {
                plan.notes.push_back("AMD HIP SDK fehlt – ROCm lädt ohne hipBLAS nicht, es rechnet Vulkan.");
                plan.backend = Backend::Vulkan;
                plan.component.clear();
            }
            break;
    }
    if (plan.component.empty()) {
        plan.backend = Backend::Vulkan;
        plan.openvino_device.clear();
        plan.allow_integrated = false;
    }
    return plan;
}

std::vector<std::string> recommendations(const Facts& facts) {
    std::vector<std::string> out;
    for (const win::Adapter& a : facts.adapters) {
        const std::string name = a.description.empty() ? win::vendor_name(a.vendor_id) : a.description;
        if (a.npu) {
            if (a.vendor_id == win::kVendorIntel) {
                out.push_back(name + " (NPU): mit dem OpenVINO-Kern nutzbar – Rechenweg „NPU (Intel OpenVINO)“. "
                                     "Deutlich langsamer als eine Grafikkarte, dafür sparsam.");
            } else {
                out.push_back(name + " (NPU): Für diese NPU gibt es keinen llama.cpp-Kern unter Windows x64.");
            }
            continue;
        }
        const std::string mem = a.dedicated_memory > 0 ? " (" + gb(a.dedicated_memory) + ")" : std::string();
        switch (a.vendor_id) {
            case win::kVendorNvidia:
                // Gemessen 2026-10-14, RTX 4070 Ti, Qwen2.5-7B: Vulkan nutzt die Tensor-Kerne schon (NV_coopmat2),
                // Prompt gleich schnell (~7000 Tok/s), Erzeugung 79 gegen 82–90 Tok/s mit CUDA.
                out.push_back(name + mem +
                              (facts.installed("cuda")
                                   ? ": CUDA ist installiert – „Automatisch“ nutzt es."
                                   : ": läuft über Vulkan (nutzt die Tensor-Kerne). CUDA bringt etwa 5–10 % schnellere "
                                     "Antworten für 627 MB (ab RTX 20xx/GTX 16xx)."));
                break;
            case win::kVendorAmd:
                out.push_back(name + mem + ": läuft über Vulkan. ROCm nur mit AMD HIP SDK (experimentell).");
                break;
            case win::kVendorIntel:
                out.push_back(name + mem +
                              (a.integrated ? ": integriert – nur auf Wunsch (OpenVINO oder SYCL), langsam."
                                            : ": läuft über Vulkan; SYCL oder OpenVINO als Alternative."));
                break;
            default:
                out.push_back(name + mem + ": läuft über Vulkan, falls der Treiber es kann.");
                break;
        }
    }
    if (out.empty()) {
        out.push_back("Keine Grafikkarte erkannt (DXCore/DXGI).");
    }
    return out;
}

}  // namespace swbh::accel
