#include "win/adapters.hpp"

#include "base/log.hpp"

#include <windows.h>
// DEFINE_GUID der DXCore-Attribute hier definieren (nur in dieser Übersetzungseinheit).
#include <initguid.h>
#include <dxcore.h>
#include <dxgi1_6.h>
#include <wrl/client.h>

#include <algorithm>
#include <cstdio>
#include <cstring>

namespace swbh::win {

namespace {

using Microsoft::WRL::ComPtr;

template <typename T>
bool property(IDXCoreAdapter* a, DXCoreAdapterProperty p, T& out) {
    if (!a->IsPropertySupported(p)) {
        return false;
    }
    return SUCCEEDED(a->GetProperty(p, sizeof(T), &out));
}

std::string driver_description(IDXCoreAdapter* a) {
    if (!a->IsPropertySupported(DXCoreAdapterProperty::DriverDescription)) {
        return {};
    }
    std::size_t size = 0;
    if (FAILED(a->GetPropertySize(DXCoreAdapterProperty::DriverDescription, &size)) || size == 0 || size > 4096) {
        return {};
    }
    std::string text(size, '\0');
    if (FAILED(a->GetProperty(DXCoreAdapterProperty::DriverDescription, size, text.data()))) {
        return {};
    }
    // DXCore liefert den Text nullterminiert in der ANSI-Codepage; Herstellernamen sind ASCII. Nicht-ASCII ersetzen,
    // statt ungültiges UTF-8 weiterzureichen.
    text.resize(std::strlen(text.c_str()));
    for (char& c : text) {
        if (static_cast<unsigned char>(c) >= 0x80) {
            c = '?';
        }
    }
    return text;
}

// Rückfall ohne DXCore (Windows 10 vor 2004, Setup erlaubt ab 1809): nur Grafikadapter, keine NPU.
std::vector<Adapter> list_dxgi() {
    std::vector<Adapter> out;
    ComPtr<IDXGIFactory1> factory;
    if (FAILED(CreateDXGIFactory1(IID_PPV_ARGS(&factory)))) {
        return out;
    }
    ComPtr<IDXGIAdapter1> a;
    for (UINT i = 0; factory->EnumAdapters1(i, &a) != DXGI_ERROR_NOT_FOUND; ++i) {
        DXGI_ADAPTER_DESC1 d{};
        if (FAILED(a->GetDesc1(&d)) || (d.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) != 0) {
            continue;
        }
        Adapter ad;
        char name[256] = {};
        WideCharToMultiByte(CP_UTF8, 0, d.Description, -1, name, sizeof name - 1, nullptr, nullptr);
        ad.description = name;
        ad.vendor_id = d.VendorId;
        ad.device_id = d.DeviceId;
        ad.dedicated_memory = d.DedicatedVideoMemory;
        // DXGI kennt kein „integriert“; iGPUs melden höchstens ein paar hundert MB eigenen Speicher.
        ad.integrated = d.DedicatedVideoMemory < 1024ull * 1024 * 1024;
        out.push_back(std::move(ad));
    }
    return out;
}

}  // namespace

std::string vendor_name(std::uint32_t vendor_id) {
    switch (vendor_id) {
        case kVendorNvidia:
            return "NVIDIA";
        case kVendorAmd:
            return "AMD";
        case kVendorIntel:
            return "Intel";
        case kVendorQualcomm:
            return "Qualcomm";
        default:
            break;
    }
    char buf[16];
    std::snprintf(buf, sizeof buf, "0x%04X", vendor_id);
    return buf;
}

std::vector<Adapter> list_adapters() {
    std::vector<Adapter> out;
    // dxcore.dll erst ab Windows 10 2004 – das Setup erlaubt 1809. Statisch importiert startete die EXE dort nicht
    // (installer/windows-baseline-dlls.json); deshalb dynamisch aus System32, sonst DXGI ohne NPU.
    HMODULE dxcore = LoadLibraryExW(L"dxcore.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
    using CreateFactory = HRESULT(WINAPI*)(REFIID, void**);
    const auto create = dxcore != nullptr
                            ? reinterpret_cast<CreateFactory>(GetProcAddress(dxcore, "DXCoreCreateAdapterFactory"))
                            : nullptr;
    ComPtr<IDXCoreAdapterFactory> factory;
    if (create == nullptr || FAILED(create(IID_PPV_ARGS(&factory)))) {
        log::info("DXCore nicht verfügbar – Grafikkarten über DXGI, NPU nicht erkennbar.");
        return list_dxgi();
    }
    std::vector<LUID> seen;
    // Zwei Listen: Rechnen (GPUs, manche NPUs) und Generic ML (NPUs ohne Compute-Shader, z. B. Intel AI Boost).
    for (const GUID* attr :
         {&DXCORE_ADAPTER_ATTRIBUTE_D3D12_CORE_COMPUTE, &DXCORE_ADAPTER_ATTRIBUTE_D3D12_GENERIC_ML}) {
        ComPtr<IDXCoreAdapterList> list;
        if (FAILED(factory->CreateAdapterList(1, attr, IID_PPV_ARGS(&list)))) {
            continue;
        }
        for (std::uint32_t i = 0; i < list->GetAdapterCount(); ++i) {
            ComPtr<IDXCoreAdapter> a;
            if (FAILED(list->GetAdapter(i, IID_PPV_ARGS(&a)))) {
                continue;
            }
            bool hardware = false;
            if (!property(a.Get(), DXCoreAdapterProperty::IsHardware, hardware) || !hardware) {
                continue;  // „Microsoft Basic Render Driver“ und ähnliche
            }
            LUID luid{};
            if (!property(a.Get(), DXCoreAdapterProperty::InstanceLuid, luid)) {
                continue;
            }
            const bool dup = std::any_of(seen.begin(), seen.end(), [&](const LUID& l) {
                return l.LowPart == luid.LowPart && l.HighPart == luid.HighPart;
            });
            if (dup) {
                continue;
            }
            seen.push_back(luid);
            Adapter ad;
            ad.description = driver_description(a.Get());
            DXCoreHardwareID hw{};
            if (property(a.Get(), DXCoreAdapterProperty::HardwareID, hw)) {
                ad.vendor_id = hw.vendorID;
                ad.device_id = hw.deviceID;
            }
            std::uint64_t mem = 0;
            if (property(a.Get(), DXCoreAdapterProperty::DedicatedAdapterMemory, mem)) {
                ad.dedicated_memory = mem;
            }
            bool integrated = false;
            if (property(a.Get(), DXCoreAdapterProperty::IsIntegrated, integrated)) {
                ad.integrated = integrated;
            }
            const bool graphics = a->IsAttributeSupported(DXCORE_ADAPTER_ATTRIBUTE_D3D12_GRAPHICS);
            ad.npu = a->IsAttributeSupported(DXCORE_HARDWARE_TYPE_ATTRIBUTE_NPU) || !graphics;
            out.push_back(std::move(ad));
        }
    }
    std::stable_sort(out.begin(), out.end(), [](const Adapter& x, const Adapter& y) { return !x.npu && y.npu; });
    return out;
}

}  // namespace swbh::win
