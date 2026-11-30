#include <windows.h>
#include <shellapi.h>
#include <wrl.h>
#include <WebView2.h>
#include <filesystem>
#include <string>
#include <iostream>

using Microsoft::WRL::Callback;
using Microsoft::WRL::ComPtr;
namespace {
constexpr wchar_t kOrigin[] = L"http://127.0.0.1:4173/";
ComPtr<ICoreWebView2Controller> controller;

void check(HRESULT result) {
    if (FAILED(result)) {
        std::cerr << "Dashboard window initialization failed, HRESULT " << std::hex << result << std::endl;
        ExitProcess(2);
    }
}
bool dashboard(LPCWSTR uri) { return uri && std::wstring_view(uri).starts_with(kOrigin); }

LRESULT CALLBACK windowProc(HWND window, UINT message, WPARAM w, LPARAM l) {
    if (message == WM_SIZE && controller) {
        RECT bounds{}; GetClientRect(window, &bounds); controller->put_Bounds(bounds);
    } else if (message == WM_CLOSE) {
        if (controller) controller->Close();
        DestroyWindow(window);
        return 0;
    } else if (message == WM_DESTROY) {
        PostQuitMessage(0);
        return 0;
    }
    return DefWindowProcW(window, message, w, l);
}
}

void runDashboardWindow(std::wstring proof, std::filesystem::path profile) {
    check(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED));
    SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    WNDCLASSW wc{};
    wc.lpfnWndProc = windowProc;
    wc.hInstance = GetModuleHandleW(nullptr);
    wc.lpszClassName = L"LiveDesktopDashboard";
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    if (!RegisterClassW(&wc)) check(HRESULT_FROM_WIN32(GetLastError()));
    HWND window = CreateWindowW(wc.lpszClassName, L"Live Desktop", WS_OVERLAPPEDWINDOW,
        CW_USEDEFAULT, CW_USEDEFAULT, 1180, 800, nullptr, nullptr, wc.hInstance, nullptr);
    if (!window) check(HRESULT_FROM_WIN32(GetLastError()));
    check(CreateCoreWebView2EnvironmentWithOptions(nullptr, profile.c_str(), nullptr,
        Callback<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler>(
        [window, proof](HRESULT status, ICoreWebView2Environment* environment) -> HRESULT {
            check(status);
            return environment->CreateCoreWebView2Controller(window,
                Callback<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler>(
                [window, proof](HRESULT result, ICoreWebView2Controller* created) -> HRESULT {
                    check(result);
                    controller = created;
                    ComPtr<ICoreWebView2> view;
                    check(controller->get_CoreWebView2(&view));
                    RECT bounds{}; GetClientRect(window, &bounds); check(controller->put_Bounds(bounds));
                    EventRegistrationToken token{};
                    check(view->add_NavigationStarting(Callback<ICoreWebView2NavigationStartingEventHandler>(
                        [](ICoreWebView2*, ICoreWebView2NavigationStartingEventArgs* args) -> HRESULT {
                            LPWSTR uri{}; check(args->get_Uri(&uri));
                            bool allowed = dashboard(uri); CoTaskMemFree(uri);
                            return args->put_Cancel(!allowed);
                        }).Get(), &token));
                    check(view->add_NewWindowRequested(Callback<ICoreWebView2NewWindowRequestedEventHandler>(
                        [window](ICoreWebView2*, ICoreWebView2NewWindowRequestedEventArgs* args) -> HRESULT {
                            BOOL initiated{}; LPWSTR uri{};
                            check(args->get_IsUserInitiated(&initiated)); check(args->get_Uri(&uri));
                            if (initiated && uri && std::wstring_view(uri).starts_with(L"https://"))
                                ShellExecuteW(window, L"open", uri, nullptr, nullptr, SW_SHOWNORMAL);
                            CoTaskMemFree(uri);
                            return args->put_Handled(TRUE);
                        }).Get(), &token));
                    check(view->AddWebResourceRequestedFilter(L"http://127.0.0.1:4173/*", COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL));
                    check(view->add_WebResourceRequested(Callback<ICoreWebView2WebResourceRequestedEventHandler>(
                        [proof](ICoreWebView2*, ICoreWebView2WebResourceRequestedEventArgs* args) -> HRESULT {
                            ComPtr<ICoreWebView2WebResourceRequest> request;
                            check(args->get_Request(&request));
                            LPWSTR uri{}; check(request->get_Uri(&uri));
                            bool allowed = dashboard(uri); CoTaskMemFree(uri);
                            if (allowed) {
                                ComPtr<ICoreWebView2HttpRequestHeaders> headers;
                                check(request->get_Headers(&headers));
                                return headers->SetHeader(L"X-Live-Desktop-Window", proof.c_str());
                            }
                            return S_OK;
                        }).Get(), &token));
                    check(view->Navigate(kOrigin));
                    ShowWindow(window, SW_SHOWNORMAL);
                    check(controller->put_IsVisible(TRUE));
                    return S_OK;
                }).Get());
        }).Get()));
    MSG msg{};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) { TranslateMessage(&msg); DispatchMessageW(&msg); }
    controller.Reset();
    CoUninitialize();
    ExitProcess(0);
}
