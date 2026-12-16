/*******************************************************************************
 * Copyright (c) 2026 Eclipse Platform Contributors.
 *
 * This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/

#include <windows.h>
#include <d3d11.h>
#include <dxgi1_2.h>
#include <d2d1_1.h>
#include <dwrite.h>
#include <jni.h>
#include <vector>
#include <string>
#include <cmath>
#include <cstring>

#define D2D_NATIVE(func) Java_org_eclipse_swt_internal_d2d_D2D_##func

namespace {

ID2D1Factory1* g_d2dFactory = nullptr;
IDWriteFactory* g_dwriteFactory = nullptr;

struct CachedTextFormat {
	HFONT hFont;
	IDWriteTextFormat* format;
};

struct CachedGradientBrush {
	jint startColor;
	jint endColor;
	jfloat alpha;
	ID2D1LinearGradientBrush* brush;
};

constexpr size_t TEXT_FORMAT_CACHE_SIZE = 32;
constexpr size_t GRADIENT_CACHE_SIZE = 32;

CachedTextFormat g_textCache[TEXT_FORMAT_CACHE_SIZE] = {};
size_t g_textCacheNext = 0;

inline UINT bucketSize(UINT v) {
	if (v < 256) return 256;
	return (v + 255u) & ~255u;
}

inline D2D1_COLOR_F colorFromRef(jint colorRef, jfloat alpha) {
	float r = static_cast<float>(colorRef & 0xFF) / 255.0f;
	float g = static_cast<float>((colorRef >> 8) & 0xFF) / 255.0f;
	float b = static_cast<float>((colorRef >> 16) & 0xFF) / 255.0f;
	return D2D1::ColorF(r, g, b, alpha);
}

struct D2DContext {
	ID3D11Device* d3dDevice = nullptr;
	ID3D11DeviceContext* d3dContext = nullptr;
	IDXGIDevice1* dxgiDevice = nullptr;
	IDXGIFactory2* dxgiFactory = nullptr;
	ID2D1Device* d2dDevice = nullptr;
	ID2D1DeviceContext* dc = nullptr;
	ID2D1SolidColorBrush* solidBrush = nullptr;

	CachedGradientBrush gradientCache[GRADIENT_CACHE_SIZE] = {};
	size_t gradientCacheNext = 0;

	// Over-allocated GDI-compatible scratch surface (256px buckets, grow-only)
	ID3D11Texture2D* sharedTex = nullptr;
	IDXGISurface1* sharedDxgiSurface = nullptr;
	ID2D1Bitmap1* sharedTargetBitmap = nullptr;
	UINT sharedW = 0;
	UINT sharedH = 0;

	bool isHardware = false;

	bool init(D3D_DRIVER_TYPE driverType) {
		if (dc && solidBrush) return true;
		UINT creationFlags = D3D11_CREATE_DEVICE_BGRA_SUPPORT | D3D11_CREATE_DEVICE_SINGLETHREADED;
		D3D_FEATURE_LEVEL featureLevels[] = {
			D3D_FEATURE_LEVEL_11_1,
			D3D_FEATURE_LEVEL_11_0,
			D3D_FEATURE_LEVEL_10_1,
			D3D_FEATURE_LEVEL_10_0
		};
		D3D_FEATURE_LEVEL obtained = D3D_FEATURE_LEVEL_11_0;
		HRESULT hr = D3D11CreateDevice(
			nullptr, driverType, nullptr, creationFlags,
			featureLevels, ARRAYSIZE(featureLevels), D3D11_SDK_VERSION,
			&d3dDevice, &obtained, &d3dContext);
		if (FAILED(hr) || !d3dDevice) {
			release();
			return false;
		}
		isHardware = (driverType == D3D_DRIVER_TYPE_HARDWARE);

		hr = d3dDevice->QueryInterface(__uuidof(IDXGIDevice1), reinterpret_cast<void**>(&dxgiDevice));
		if (FAILED(hr) || !dxgiDevice) {
			release();
			return false;
		}
		dxgiDevice->SetMaximumFrameLatency(1);

		IDXGIAdapter* adapter = nullptr;
		if (SUCCEEDED(dxgiDevice->GetAdapter(&adapter)) && adapter) {
			adapter->GetParent(__uuidof(IDXGIFactory2), reinterpret_cast<void**>(&dxgiFactory));
			adapter->Release();
		}
		if (!dxgiFactory) {
			release();
			return false;
		}

		hr = g_d2dFactory->CreateDevice(dxgiDevice, &d2dDevice);
		if (FAILED(hr) || !d2dDevice) {
			release();
			return false;
		}

		hr = d2dDevice->CreateDeviceContext(D2D1_DEVICE_CONTEXT_OPTIONS_NONE, &dc);
		if (FAILED(hr) || !dc) {
			release();
			return false;
		}
		dc->SetDpi(96.0f, 96.0f);

		hr = dc->CreateSolidColorBrush(D2D1::ColorF(D2D1::ColorF::Black), &solidBrush);
		if (FAILED(hr) || !solidBrush) {
			release();
			return false;
		}
		return true;
	}

	void releaseSharedSurface() {
		if (sharedTargetBitmap) { sharedTargetBitmap->Release(); sharedTargetBitmap = nullptr; }
		if (sharedDxgiSurface) { sharedDxgiSurface->Release(); sharedDxgiSurface = nullptr; }
		if (sharedTex) { sharedTex->Release(); sharedTex = nullptr; }
		sharedW = 0;
		sharedH = 0;
	}

	bool ensureSharedSurface(UINT reqW, UINT reqH) {
		if (sharedTargetBitmap && reqW <= sharedW && reqH <= sharedH) {
			return true;
		}
		UINT newW = bucketSize(reqW > sharedW ? reqW : sharedW);
		UINT newH = bucketSize(reqH > sharedH ? reqH : sharedH);
		releaseSharedSurface();

		D3D11_TEXTURE2D_DESC desc = {};
		desc.Width = newW;
		desc.Height = newH;
		desc.MipLevels = 1;
		desc.ArraySize = 1;
		desc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
		desc.SampleDesc.Count = 1;
		desc.Usage = D3D11_USAGE_DEFAULT;
		desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
		desc.MiscFlags = D3D11_RESOURCE_MISC_GDI_COMPATIBLE;

		HRESULT hr = d3dDevice->CreateTexture2D(&desc, nullptr, &sharedTex);
		if (FAILED(hr) || !sharedTex) {
			releaseSharedSurface();
			return false;
		}
		hr = sharedTex->QueryInterface(__uuidof(IDXGISurface1), reinterpret_cast<void**>(&sharedDxgiSurface));
		if (FAILED(hr) || !sharedDxgiSurface) {
			releaseSharedSurface();
			return false;
		}
		D2D1_BITMAP_PROPERTIES1 props = D2D1::BitmapProperties1(
			D2D1_BITMAP_OPTIONS_TARGET | D2D1_BITMAP_OPTIONS_CANNOT_DRAW | D2D1_BITMAP_OPTIONS_GDI_COMPATIBLE,
			D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED),
			96.0f, 96.0f);

		hr = dc->CreateBitmapFromDxgiSurface(sharedDxgiSurface, &props, &sharedTargetBitmap);
		if (FAILED(hr) || !sharedTargetBitmap) {
			releaseSharedSurface();
			return false;
		}
		sharedW = newW;
		sharedH = newH;
		return true;
	}

	void release() {
		for (size_t i = 0; i < GRADIENT_CACHE_SIZE; ++i) {
			if (gradientCache[i].brush) {
				gradientCache[i].brush->Release();
				gradientCache[i].brush = nullptr;
			}
		}
		gradientCacheNext = 0;
		releaseSharedSurface();
		if (solidBrush) { solidBrush->Release(); solidBrush = nullptr; }
		if (dc) { dc->Release(); dc = nullptr; }
		if (d2dDevice) { d2dDevice->Release(); d2dDevice = nullptr; }
		if (dxgiFactory) { dxgiFactory->Release(); dxgiFactory = nullptr; }
		if (dxgiDevice) { dxgiDevice->Release(); dxgiDevice = nullptr; }
		if (d3dContext) { d3dContext->Release(); d3dContext = nullptr; }
		if (d3dDevice) { d3dDevice->Release(); d3dDevice = nullptr; }
	}
};

// Hardware GPU context (for steady-state zero-readback flip-model swap chains)
D2DContext g_gpu;
// WARP AVX2 SIMD software context (zero GPU->CPU flush stalls for GDI BitBlt / active resize)
D2DContext g_warp;
// Currently active context between begin*Paint and end*Paint
D2DContext* g_active = nullptr;

// Active frame state for shared-surface Blt
HDC g_activeBltHdc = nullptr;
int g_activeBltLeft = 0;
int g_activeBltTop = 0;
int g_activeBltWidth = 0;
int g_activeBltHeight = 0;
bool g_activeClipPushed = false;

// Dual-context cached bitmap so an Image draws with zero re-uploads on both GPU and WARP contexts
struct D2DBitmapPair {
	ID2D1Bitmap1* gpuBmp;
	ID2D1Bitmap1* warpBmp;

	~D2DBitmapPair() {
		if (gpuBmp) { gpuBmp->Release(); gpuBmp = nullptr; }
		if (warpBmp) { warpBmp->Release(); warpBmp = nullptr; }
	}
};

// Per-HWND adaptive flip-model swap chain state (promoted after size stabilizes)
struct HwndSurface {
	HWND hwnd;
	bool vsync;
	IDXGISwapChain1* swapChain;
	ID2D1Bitmap1* backBufferBitmap;
	UINT swapW;
	UINT swapH;
	UINT lastW;
	UINT lastH;
	int stableCount;
	bool activeFrameUsesSwapChain;

	HwndSurface(HWND h, bool v)
		: hwnd(h), vsync(v), swapChain(nullptr), backBufferBitmap(nullptr),
		  swapW(0), swapH(0), lastW(0), lastH(0), stableCount(0),
		  activeFrameUsesSwapChain(false) {}

	void releaseSwapChain() {
		if (backBufferBitmap) { backBufferBitmap->Release(); backBufferBitmap = nullptr; }
		if (swapChain) { swapChain->Release(); swapChain = nullptr; }
		swapW = 0;
		swapH = 0;
	}

	~HwndSurface() {
		releaseSwapChain();
	}
};

constexpr jlong SHARED_TARGET_TOKEN = 1;

inline ID2D1SolidColorBrush* brushWithColor(jint colorRef, jfloat alpha) {
	g_active->solidBrush->SetColor(colorFromRef(colorRef, alpha));
	return g_active->solidBrush;
}

bool ensureHwndSwapChain(HwndSurface* s, UINT w, UINT h) {
	if (s->swapChain && s->backBufferBitmap && s->swapW == w && s->swapH == h) {
		return true;
	}
	if (!g_gpu.dxgiFactory || !g_gpu.d3dDevice || !g_gpu.dc) return false;

	if (s->swapChain) {
		if (s->backBufferBitmap) {
			s->backBufferBitmap->Release();
			s->backBufferBitmap = nullptr;
		}
		g_gpu.dc->SetTarget(nullptr);
		HRESULT hr = s->swapChain->ResizeBuffers(2, w, h, DXGI_FORMAT_B8G8R8A8_UNORM, 0);
		if (FAILED(hr)) {
			s->releaseSwapChain();
		}
	}

	if (!s->swapChain) {
		DXGI_SWAP_CHAIN_DESC1 scDesc = {};
		scDesc.Width = w;
		scDesc.Height = h;
		scDesc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
		scDesc.SampleDesc.Count = 1;
		scDesc.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
		scDesc.BufferCount = 2;
		scDesc.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;
		scDesc.Scaling = DXGI_SCALING_NONE;
		scDesc.AlphaMode = DXGI_ALPHA_MODE_IGNORE;

		HRESULT hr = g_gpu.dxgiFactory->CreateSwapChainForHwnd(
			g_gpu.d3dDevice, s->hwnd, &scDesc, nullptr, nullptr, &s->swapChain);
		if (FAILED(hr) || !s->swapChain) {
			scDesc.Scaling = DXGI_SCALING_STRETCH;
			hr = g_gpu.dxgiFactory->CreateSwapChainForHwnd(
				g_gpu.d3dDevice, s->hwnd, &scDesc, nullptr, nullptr, &s->swapChain);
			if (FAILED(hr) || !s->swapChain) {
				s->releaseSwapChain();
				return false;
			}
		}
		g_gpu.dxgiFactory->MakeWindowAssociation(s->hwnd, DXGI_MWA_NO_ALT_ENTER);
	}

	IDXGISurface* backBuf = nullptr;
	HRESULT hr = s->swapChain->GetBuffer(0, __uuidof(IDXGISurface), reinterpret_cast<void**>(&backBuf));
	if (FAILED(hr) || !backBuf) {
		s->releaseSwapChain();
		return false;
	}
	D2D1_BITMAP_PROPERTIES1 props = D2D1::BitmapProperties1(
		D2D1_BITMAP_OPTIONS_TARGET | D2D1_BITMAP_OPTIONS_CANNOT_DRAW,
		D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_IGNORE),
		96.0f, 96.0f);

	hr = g_gpu.dc->CreateBitmapFromDxgiSurface(backBuf, &props, &s->backBufferBitmap);
	backBuf->Release();
	if (FAILED(hr) || !s->backBufferBitmap) {
		s->releaseSwapChain();
		return false;
	}
	s->swapW = w;
	s->swapH = h;
	return true;
}

bool beginSharedPaint(D2DContext* ctx, HDC destHdc, int left, int top, int width, int height) {
	if (!ctx || !ctx->dc || !destHdc || width <= 0 || height <= 0) return false;
	if (!ctx->ensureSharedSurface(static_cast<UINT>(width), static_cast<UINT>(height))) return false;

	g_active = ctx;
	g_activeBltHdc = destHdc;
	g_activeBltLeft = left;
	g_activeBltTop = top;
	g_activeBltWidth = width;
	g_activeBltHeight = height;

	ctx->dc->SetTarget(ctx->sharedTargetBitmap);
	ctx->dc->BeginDraw();
	ctx->dc->SetTransform(D2D1::Matrix3x2F::Translation(static_cast<float>(-left), static_cast<float>(-top)));
	ctx->dc->PushAxisAlignedClip(
		D2D1::RectF(static_cast<float>(left), static_cast<float>(top),
			static_cast<float>(left + width), static_cast<float>(top + height)),
		D2D1_ANTIALIAS_MODE_ALIASED);
	g_activeClipPushed = true;
	return true;
}

jint endSharedPaint() {
	D2DContext* ctx = g_active;
	if (!ctx || !ctx->dc) return 0;
	if (g_activeClipPushed) {
		ctx->dc->PopAxisAlignedClip();
		g_activeClipPushed = false;
	}
	HRESULT hr = ctx->dc->EndDraw();
	ctx->dc->SetTarget(nullptr);

	if (SUCCEEDED(hr) && ctx->sharedDxgiSurface && g_activeBltHdc) {
		HDC srcDc = nullptr;
		if (SUCCEEDED(ctx->sharedDxgiSurface->GetDC(FALSE, &srcDc)) && srcDc) {
			BitBlt(g_activeBltHdc, g_activeBltLeft, g_activeBltTop,
				g_activeBltWidth, g_activeBltHeight, srcDc, 0, 0, SRCCOPY);
			RECT emptyRect = { 0, 0, 0, 0 };
			ctx->sharedDxgiSurface->ReleaseDC(&emptyRect);
		}
	}
	g_activeBltHdc = nullptr;
	g_active = nullptr;
	return static_cast<jint>(hr);
}

IDWriteTextFormat* getTextFormat(HFONT hFont) {
	if (!g_dwriteFactory) return nullptr;
	for (size_t i = 0; i < TEXT_FORMAT_CACHE_SIZE; ++i) {
		if (g_textCache[i].format && g_textCache[i].hFont == hFont) {
			return g_textCache[i].format;
		}
	}

	LOGFONTW lf = {};
	const wchar_t* face = L"Segoe UI";
	float size = 12.0f;
	DWRITE_FONT_WEIGHT weight = DWRITE_FONT_WEIGHT_NORMAL;
	DWRITE_FONT_STYLE style = DWRITE_FONT_STYLE_NORMAL;

	if (hFont && GetObjectW(hFont, sizeof(lf), &lf) > 0) {
		if (lf.lfFaceName[0] != 0) face = lf.lfFaceName;
		if (lf.lfHeight != 0) size = static_cast<float>(abs(lf.lfHeight));
		if (lf.lfWeight > 0) weight = static_cast<DWRITE_FONT_WEIGHT>(lf.lfWeight);
		if (lf.lfItalic != 0) style = DWRITE_FONT_STYLE_ITALIC;
	}

	IDWriteTextFormat* fmt = nullptr;
	HRESULT hr = g_dwriteFactory->CreateTextFormat(
		face, nullptr, weight, style, DWRITE_FONT_STRETCH_NORMAL, size, L"", &fmt);
	if (FAILED(hr) || !fmt) return nullptr;
	fmt->SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP);

	size_t slot = g_textCacheNext;
	g_textCacheNext = (g_textCacheNext + 1) % TEXT_FORMAT_CACHE_SIZE;
	if (g_textCache[slot].format) {
		g_textCache[slot].format->Release();
	}
	g_textCache[slot].hFont = hFont;
	g_textCache[slot].format = fmt;
	return fmt;
}

void cleanupAll() {
	g_active = nullptr;
	for (size_t i = 0; i < TEXT_FORMAT_CACHE_SIZE; ++i) {
		if (g_textCache[i].format) {
			g_textCache[i].format->Release();
			g_textCache[i].format = nullptr;
		}
	}
	g_textCacheNext = 0;
	g_gpu.release();
	g_warp.release();
	if (g_dwriteFactory) { g_dwriteFactory->Release(); g_dwriteFactory = nullptr; }
	if (g_d2dFactory) { g_d2dFactory->Release(); g_d2dFactory = nullptr; }
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL D2D_NATIVE(init)(JNIEnv*, jclass) {
	if (g_d2dFactory && g_dwriteFactory && (g_gpu.dc || g_warp.dc)) {
		return JNI_TRUE;
	}

	D2D1_FACTORY_OPTIONS opts = {};
	HRESULT hr = D2D1CreateFactory(
		D2D1_FACTORY_TYPE_SINGLE_THREADED,
		__uuidof(ID2D1Factory1),
		&opts,
		reinterpret_cast<void**>(&g_d2dFactory));
	if (FAILED(hr) || !g_d2dFactory) {
		cleanupAll();
		return JNI_FALSE;
	}

	hr = DWriteCreateFactory(
		DWRITE_FACTORY_TYPE_SHARED,
		__uuidof(IDWriteFactory),
		reinterpret_cast<IUnknown**>(&g_dwriteFactory));
	if (FAILED(hr) || !g_dwriteFactory) {
		cleanupAll();
		return JNI_FALSE;
	}

	bool hasGpu = g_gpu.init(D3D_DRIVER_TYPE_HARDWARE);
	bool hasWarp = g_warp.init(D3D_DRIVER_TYPE_WARP);
	if (!hasGpu && !hasWarp) {
		cleanupAll();
		return JNI_FALSE;
	}
	return JNI_TRUE;
}

JNIEXPORT void JNICALL D2D_NATIVE(shutdown)(JNIEnv*, jclass) {
	cleanupAll();
}

JNIEXPORT jstring JNICALL D2D_NATIVE(getAdapterInfo)(JNIEnv* env, jclass) {
	std::wstring info = L"Unknown";
	D2DContext* ctx = g_gpu.dxgiDevice ? &g_gpu : &g_warp;
	if (ctx->dxgiDevice) {
		IDXGIAdapter* adapter = nullptr;
		if (SUCCEEDED(ctx->dxgiDevice->GetAdapter(&adapter)) && adapter) {
			IDXGIAdapter1* adapter1 = nullptr;
			if (SUCCEEDED(adapter->QueryInterface(__uuidof(IDXGIAdapter1), reinterpret_cast<void**>(&adapter1))) && adapter1) {
				DXGI_ADAPTER_DESC1 desc;
				if (SUCCEEDED(adapter1->GetDesc1(&desc))) {
					info = desc.Description;
					if ((desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) != 0) {
						info += L" (SOFTWARE/WARP, D2D 1.1)";
					} else {
						info += L" (HARDWARE GPU + WARP Resize, D2D 1.1)";
					}
				}
				adapter1->Release();
			}
			adapter->Release();
		}
	}
	return env->NewString(reinterpret_cast<const jchar*>(info.c_str()), static_cast<jsize>(info.size()));
}

JNIEXPORT jlong JNICALL D2D_NATIVE(createHwndTarget)(JNIEnv*, jclass, jlong hwnd, jint, jint, jboolean vsync) {
	if ((!g_gpu.dc && !g_warp.dc) || hwnd == 0) return 0;
	HwndSurface* s = new HwndSurface(reinterpret_cast<HWND>(hwnd), vsync != JNI_FALSE);
	return reinterpret_cast<jlong>(s);
}

JNIEXPORT jboolean JNICALL D2D_NATIVE(resizeHwndTarget)(JNIEnv*, jclass, jlong target, jint width, jint height) {
	if (target == 0 || target == SHARED_TARGET_TOKEN) return JNI_TRUE;
	HwndSurface* s = reinterpret_cast<HwndSurface*>(target);
	UINT w = width > 0 ? static_cast<UINT>(width) : 1;
	UINT h = height > 0 ? static_cast<UINT>(height) : 1;
	if (w != s->swapW || h != s->swapH) {
		s->stableCount = 0;
	}
	return JNI_TRUE;
}

JNIEXPORT jlong JNICALL D2D_NATIVE(createDcTarget)(JNIEnv*, jclass) {
	if (!g_warp.dc && !g_gpu.dc) return 0;
	return SHARED_TARGET_TOKEN;
}

JNIEXPORT jboolean JNICALL D2D_NATIVE(beginDcPaint)(JNIEnv*, jclass, jlong hdc, jint left, jint top, jint width, jint height) {
	// Use WARP SIMD shared surface for GDI BitBlt interop: zero GPU->CPU pipeline stalls!
	D2DContext* ctx = g_warp.dc ? &g_warp : &g_gpu;
	return beginSharedPaint(ctx, reinterpret_cast<HDC>(hdc), left, top, width, height) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL D2D_NATIVE(endDcPaint)(JNIEnv*, jclass) {
	return endSharedPaint();
}

JNIEXPORT jboolean JNICALL D2D_NATIVE(beginHwndPaint)(JNIEnv*, jclass, jlong target, jlong hdc, jint clientW, jint clientH, jint psLeft, jint psTop, jint psW, jint psH) {
	if (target == 0 || target == SHARED_TARGET_TOKEN || clientW <= 0 || clientH <= 0) return JNI_FALSE;
	HwndSurface* s = reinterpret_cast<HwndSurface*>(target);
	UINT w = static_cast<UINT>(clientW);
	UINT h = static_cast<UINT>(clientH);

	if (w == s->lastW && h == s->lastH) {
		if (s->stableCount < 10) s->stableCount++;
	} else {
		s->lastW = w;
		s->lastH = h;
		s->stableCount = 1;
	}

	// Steady-state size (>= 2 paints at same size): promote to zero-readback Hardware GPU Flip-Model SwapChain
	if (g_gpu.dc && s->stableCount >= 2 && ensureHwndSwapChain(s, w, h)) {
		s->activeFrameUsesSwapChain = true;
		g_active = &g_gpu;
		g_gpu.dc->SetTarget(s->backBufferBitmap);
		g_gpu.dc->BeginDraw();
		g_gpu.dc->SetTransform(D2D1::Matrix3x2F::Identity());
		return JNI_TRUE;
	}

	// Actively resizing: release stale flip-model swap chain (once) and render via WARP SIMD shared surface -> BitBlt
	// Zero ResizeBuffers(), zero GPU->CPU readback stalls!
	if (s->swapChain) {
		s->releaseSwapChain();
	}
	s->activeFrameUsesSwapChain = false;
	D2DContext* ctx = g_warp.dc ? &g_warp : &g_gpu;
	return beginSharedPaint(ctx, reinterpret_cast<HDC>(hdc), psLeft, psTop, psW, psH) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL D2D_NATIVE(endHwndPaint)(JNIEnv*, jclass, jlong target) {
	if (target == 0 || target == SHARED_TARGET_TOKEN) return 0;
	HwndSurface* s = reinterpret_cast<HwndSurface*>(target);
	if (!s->activeFrameUsesSwapChain) {
		return endSharedPaint();
	}
	HRESULT hr = g_gpu.dc->EndDraw();
	g_gpu.dc->SetTarget(nullptr);
	g_active = nullptr;
	if (SUCCEEDED(hr) && s->swapChain) {
		HRESULT phr = s->swapChain->Present(s->vsync ? 1 : 0, 0);
		if (phr == DXGI_ERROR_DEVICE_REMOVED || phr == DXGI_ERROR_DEVICE_RESET) {
			hr = static_cast<HRESULT>(D2DERR_RECREATE_TARGET);
		}
	}
	return static_cast<jint>(hr);
}

JNIEXPORT void JNICALL D2D_NATIVE(destroyTarget)(JNIEnv*, jclass, jlong target) {
	if (target == 0 || target == SHARED_TARGET_TOKEN) return;
	HwndSurface* s = reinterpret_cast<HwndSurface*>(target);
	delete s;
}

JNIEXPORT void JNICALL D2D_NATIVE(clear)(JNIEnv*, jclass, jlong, jint colorRef) {
	if (!g_active || !g_active->dc) return;
	g_active->dc->Clear(colorFromRef(colorRef, 1.0f));
}

JNIEXPORT void JNICALL D2D_NATIVE(setAntialias)(JNIEnv*, jclass, jlong, jboolean antialias) {
	if (!g_active || !g_active->dc) return;
	g_active->dc->SetAntialiasMode(antialias ? D2D1_ANTIALIAS_MODE_PER_PRIMITIVE : D2D1_ANTIALIAS_MODE_ALIASED);
}

JNIEXPORT void JNICALL D2D_NATIVE(setTransform)(JNIEnv*, jclass, jlong, jfloat m11, jfloat m12, jfloat m21, jfloat m22, jfloat dx, jfloat dy) {
	if (!g_active || !g_active->dc) return;
	float tx = dx - static_cast<float>(g_activeClipPushed ? g_activeBltLeft : 0);
	float ty = dy - static_cast<float>(g_activeClipPushed ? g_activeBltTop : 0);
	g_active->dc->SetTransform(D2D1::Matrix3x2F(m11, m12, m21, m22, tx, ty));
}

JNIEXPORT void JNICALL D2D_NATIVE(pushClip)(JNIEnv*, jclass, jlong, jfloat left, jfloat top, jfloat right, jfloat bottom) {
	if (!g_active || !g_active->dc) return;
	g_active->dc->PushAxisAlignedClip(D2D1::RectF(left, top, right, bottom), D2D1_ANTIALIAS_MODE_ALIASED);
}

JNIEXPORT void JNICALL D2D_NATIVE(popClip)(JNIEnv*, jclass, jlong) {
	if (!g_active || !g_active->dc) return;
	g_active->dc->PopAxisAlignedClip();
}

JNIEXPORT void JNICALL D2D_NATIVE(fillRectangle)(JNIEnv*, jclass, jlong, jfloat x, jfloat y, jfloat w, jfloat h, jint colorRef, jfloat alpha) {
	if (!g_active || !g_active->dc) return;
	g_active->dc->FillRectangle(D2D1::RectF(x, y, x + w, y + h), brushWithColor(colorRef, alpha));
}

JNIEXPORT void JNICALL D2D_NATIVE(drawRectangle)(JNIEnv*, jclass, jlong, jfloat x, jfloat y, jfloat w, jfloat h, jint colorRef, jfloat alpha, jfloat strokeWidth) {
	if (!g_active || !g_active->dc) return;
	float sw = strokeWidth > 0.0f ? strokeWidth : 1.0f;
	float off = (sw <= 1.0f) ? 0.5f : 0.0f;
	g_active->dc->DrawRectangle(D2D1::RectF(x + off, y + off, x + w + off, y + h + off), brushWithColor(colorRef, alpha), sw);
}

JNIEXPORT void JNICALL D2D_NATIVE(fillRoundRectangle)(JNIEnv*, jclass, jlong, jfloat x, jfloat y, jfloat w, jfloat h, jfloat rx, jfloat ry, jint colorRef, jfloat alpha) {
	if (!g_active || !g_active->dc) return;
	g_active->dc->FillRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(x, y, x + w, y + h), rx, ry), brushWithColor(colorRef, alpha));
}

JNIEXPORT void JNICALL D2D_NATIVE(drawRoundRectangle)(JNIEnv*, jclass, jlong, jfloat x, jfloat y, jfloat w, jfloat h, jfloat rx, jfloat ry, jint colorRef, jfloat alpha, jfloat strokeWidth) {
	if (!g_active || !g_active->dc) return;
	float sw = strokeWidth > 0.0f ? strokeWidth : 1.0f;
	float off = (sw <= 1.0f) ? 0.5f : 0.0f;
	g_active->dc->DrawRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(x + off, y + off, x + w + off, y + h + off), rx, ry), brushWithColor(colorRef, alpha), sw);
}

JNIEXPORT void JNICALL D2D_NATIVE(fillEllipse)(JNIEnv*, jclass, jlong, jfloat cx, jfloat cy, jfloat rx, jfloat ry, jint colorRef, jfloat alpha) {
	if (!g_active || !g_active->dc) return;
	g_active->dc->FillEllipse(D2D1::Ellipse(D2D1::Point2F(cx, cy), rx, ry), brushWithColor(colorRef, alpha));
}

JNIEXPORT void JNICALL D2D_NATIVE(drawEllipse)(JNIEnv*, jclass, jlong, jfloat cx, jfloat cy, jfloat rx, jfloat ry, jint colorRef, jfloat alpha, jfloat strokeWidth) {
	if (!g_active || !g_active->dc) return;
	float sw = strokeWidth > 0.0f ? strokeWidth : 1.0f;
	g_active->dc->DrawEllipse(D2D1::Ellipse(D2D1::Point2F(cx, cy), rx, ry), brushWithColor(colorRef, alpha), sw);
}

JNIEXPORT void JNICALL D2D_NATIVE(drawLine)(JNIEnv*, jclass, jlong, jfloat x1, jfloat y1, jfloat x2, jfloat y2, jint colorRef, jfloat alpha, jfloat strokeWidth) {
	if (!g_active || !g_active->dc) return;
	float sw = strokeWidth > 0.0f ? strokeWidth : 1.0f;
	float off = (sw <= 1.0f) ? 0.5f : 0.0f;
	g_active->dc->DrawLine(D2D1::Point2F(x1 + off, y1 + off), D2D1::Point2F(x2 + off, y2 + off), brushWithColor(colorRef, alpha), sw);
}

JNIEXPORT void JNICALL D2D_NATIVE(drawPolyline)(JNIEnv* env, jclass, jlong, jintArray points, jint count, jint colorRef, jfloat alpha, jfloat strokeWidth, jboolean closed) {
	if (!g_active || !g_active->dc || !g_d2dFactory || !points || count < 2) return;
	jint* pts = static_cast<jint*>(env->GetPrimitiveArrayCritical(points, nullptr));
	if (!pts) return;

	ID2D1PathGeometry* geo = nullptr;
	if (SUCCEEDED(g_d2dFactory->CreatePathGeometry(&geo)) && geo) {
		ID2D1GeometrySink* sink = nullptr;
		if (SUCCEEDED(geo->Open(&sink)) && sink) {
			float off = (strokeWidth <= 1.0f) ? 0.5f : 0.0f;
			sink->BeginFigure(D2D1::Point2F(static_cast<float>(pts[0]) + off, static_cast<float>(pts[1]) + off), D2D1_FIGURE_BEGIN_HOLLOW);
			for (jint i = 1; i < count; ++i) {
				sink->AddLine(D2D1::Point2F(static_cast<float>(pts[i * 2]) + off, static_cast<float>(pts[i * 2 + 1]) + off));
			}
			sink->EndFigure(closed ? D2D1_FIGURE_END_CLOSED : D2D1_FIGURE_END_OPEN);
			sink->Close();
			sink->Release();
		}
		env->ReleasePrimitiveArrayCritical(points, pts, JNI_ABORT);
		float sw = strokeWidth > 0.0f ? strokeWidth : 1.0f;
		g_active->dc->DrawGeometry(geo, brushWithColor(colorRef, alpha), sw);
		geo->Release();
	} else {
		env->ReleasePrimitiveArrayCritical(points, pts, JNI_ABORT);
	}
}

JNIEXPORT void JNICALL D2D_NATIVE(fillPolygon)(JNIEnv* env, jclass, jlong, jintArray points, jint count, jint colorRef, jfloat alpha, jboolean winding) {
	if (!g_active || !g_active->dc || !g_d2dFactory || !points || count < 3) return;
	jint* pts = static_cast<jint*>(env->GetPrimitiveArrayCritical(points, nullptr));
	if (!pts) return;

	ID2D1PathGeometry* geo = nullptr;
	if (SUCCEEDED(g_d2dFactory->CreatePathGeometry(&geo)) && geo) {
		ID2D1GeometrySink* sink = nullptr;
		if (SUCCEEDED(geo->Open(&sink)) && sink) {
			sink->SetFillMode(winding ? D2D1_FILL_MODE_WINDING : D2D1_FILL_MODE_ALTERNATE);
			sink->BeginFigure(D2D1::Point2F(static_cast<float>(pts[0]), static_cast<float>(pts[1])), D2D1_FIGURE_BEGIN_FILLED);
			for (jint i = 1; i < count; ++i) {
				sink->AddLine(D2D1::Point2F(static_cast<float>(pts[i * 2]), static_cast<float>(pts[i * 2 + 1])));
			}
			sink->EndFigure(D2D1_FIGURE_END_CLOSED);
			sink->Close();
			sink->Release();
		}
		env->ReleasePrimitiveArrayCritical(points, pts, JNI_ABORT);
		g_active->dc->FillGeometry(geo, brushWithColor(colorRef, alpha));
		geo->Release();
	} else {
		env->ReleasePrimitiveArrayCritical(points, pts, JNI_ABORT);
	}
}

JNIEXPORT void JNICALL D2D_NATIVE(fillGradientRectangle)(JNIEnv*, jclass, jlong, jfloat x, jfloat y, jfloat w, jfloat h, jint startColorRef, jint endColorRef, jfloat alpha, jboolean vertical) {
	if (!g_active || !g_active->dc) return;
	D2DContext* ctx = g_active;

	ID2D1LinearGradientBrush* gradBrush = nullptr;
	for (size_t i = 0; i < GRADIENT_CACHE_SIZE; ++i) {
		if (ctx->gradientCache[i].brush &&
			ctx->gradientCache[i].startColor == startColorRef &&
			ctx->gradientCache[i].endColor == endColorRef &&
			ctx->gradientCache[i].alpha == alpha) {
			gradBrush = ctx->gradientCache[i].brush;
			break;
		}
	}

	D2D1_POINT_2F startPt = D2D1::Point2F(x, y);
	D2D1_POINT_2F endPt = vertical ? D2D1::Point2F(x, y + h) : D2D1::Point2F(x + w, y);

	if (!gradBrush) {
		D2D1_GRADIENT_STOP stops[2];
		stops[0].position = 0.0f;
		stops[0].color = colorFromRef(startColorRef, alpha);
		stops[1].position = 1.0f;
		stops[1].color = colorFromRef(endColorRef, alpha);

		ID2D1GradientStopCollection* stopColl = nullptr;
		if (FAILED(ctx->dc->CreateGradientStopCollection(stops, 2, &stopColl)) || !stopColl) return;

		D2D1_LINEAR_GRADIENT_BRUSH_PROPERTIES props = D2D1::LinearGradientBrushProperties(startPt, endPt);
		HRESULT hr = ctx->dc->CreateLinearGradientBrush(props, stopColl, &gradBrush);
		stopColl->Release();
		if (FAILED(hr) || !gradBrush) return;

		size_t slot = ctx->gradientCacheNext;
		ctx->gradientCacheNext = (ctx->gradientCacheNext + 1) % GRADIENT_CACHE_SIZE;
		if (ctx->gradientCache[slot].brush) {
			ctx->gradientCache[slot].brush->Release();
		}
		ctx->gradientCache[slot].startColor = startColorRef;
		ctx->gradientCache[slot].endColor = endColorRef;
		ctx->gradientCache[slot].alpha = alpha;
		ctx->gradientCache[slot].brush = gradBrush;
	} else {
		gradBrush->SetStartPoint(startPt);
		gradBrush->SetEndPoint(endPt);
	}

	ctx->dc->FillRectangle(D2D1::RectF(x, y, x + w, y + h), gradBrush);
}

JNIEXPORT jlong JNICALL D2D_NATIVE(createBitmapFromHBitmap)(JNIEnv*, jclass, jlong, jlong hBitmapLong, jint transparentPixel) {
	HBITMAP hBitmap = reinterpret_cast<HBITMAP>(hBitmapLong);
	if ((!g_gpu.dc && !g_warp.dc) || !hBitmap) return 0;

	BITMAP bm = {};
	if (GetObjectW(hBitmap, sizeof(bm), &bm) == 0 || bm.bmWidth <= 0 || bm.bmHeight <= 0) {
		return 0;
	}

	int w = bm.bmWidth;
	int h = bm.bmHeight;
	bool is32Dib = (bm.bmBits != nullptr && bm.bmPlanes * bm.bmBitsPixel == 32);
	std::vector<BYTE> pixels(static_cast<size_t>(w) * static_cast<size_t>(h) * 4);

	BITMAPINFO bmi = {};
	bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
	bmi.bmiHeader.biWidth = w;
	bmi.bmiHeader.biHeight = -h; // top-down
	bmi.bmiHeader.biPlanes = 1;
	bmi.bmiHeader.biBitCount = 32;
	bmi.bmiHeader.biCompression = BI_RGB;

	HDC screenDc = GetDC(nullptr);
	int lines = GetDIBits(screenDc, hBitmap, 0, static_cast<UINT>(h), pixels.data(), &bmi, DIB_RGB_COLORS);
	ReleaseDC(nullptr, screenDc);
	if (lines == 0) return 0;

	if (!is32Dib) {
		if (transparentPixel != -1) {
			BYTE tr = static_cast<BYTE>(transparentPixel & 0xFF);
			BYTE tg = static_cast<BYTE>((transparentPixel >> 8) & 0xFF);
			BYTE tb = static_cast<BYTE>((transparentPixel >> 16) & 0xFF);
			for (size_t i = 0; i < pixels.size(); i += 4) {
				if (pixels[i] == tb && pixels[i + 1] == tg && pixels[i + 2] == tr) {
					pixels[i] = pixels[i + 1] = pixels[i + 2] = pixels[i + 3] = 0;
				} else {
					pixels[i + 3] = 0xFF;
				}
			}
		} else {
			for (size_t i = 0; i < pixels.size(); i += 4) {
				pixels[i + 3] = 0xFF;
			}
		}
	}

	D2D1_BITMAP_PROPERTIES1 bmpProps = D2D1::BitmapProperties1(
		D2D1_BITMAP_OPTIONS_NONE,
		D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED),
		96.0f, 96.0f);

	D2DBitmapPair* pair = new D2DBitmapPair{ nullptr, nullptr };
	if (g_gpu.dc) {
		g_gpu.dc->CreateBitmap(D2D1::SizeU(static_cast<UINT32>(w), static_cast<UINT32>(h)),
			pixels.data(), static_cast<UINT32>(w * 4), &bmpProps, &pair->gpuBmp);
	}
	if (g_warp.dc) {
		g_warp.dc->CreateBitmap(D2D1::SizeU(static_cast<UINT32>(w), static_cast<UINT32>(h)),
			pixels.data(), static_cast<UINT32>(w * 4), &bmpProps, &pair->warpBmp);
	}
	if (!pair->gpuBmp && !pair->warpBmp) {
		delete pair;
		return 0;
	}
	return reinterpret_cast<jlong>(pair);
}

JNIEXPORT void JNICALL D2D_NATIVE(destroyBitmap)(JNIEnv*, jclass, jlong bitmap) {
	D2DBitmapPair* pair = reinterpret_cast<D2DBitmapPair*>(bitmap);
	delete pair;
}

JNIEXPORT void JNICALL D2D_NATIVE(drawBitmap)(JNIEnv*, jclass, jlong, jlong bitmap, jfloat dstX, jfloat dstY, jfloat dstW, jfloat dstH, jfloat srcX, jfloat srcY, jfloat srcW, jfloat srcH, jfloat alpha, jboolean linear) {
	if (!g_active || !g_active->dc || !bitmap) return;
	D2DBitmapPair* pair = reinterpret_cast<D2DBitmapPair*>(bitmap);
	ID2D1Bitmap1* bmp = g_active->isHardware ? pair->gpuBmp : pair->warpBmp;
	if (!bmp) return;
	D2D1_RECT_F dst = D2D1::RectF(dstX, dstY, dstX + dstW, dstY + dstH);
	D2D1_RECT_F src = D2D1::RectF(srcX, srcY, srcX + srcW, srcY + srcH);
	D2D1_BITMAP_INTERPOLATION_MODE interp = linear ? D2D1_BITMAP_INTERPOLATION_MODE_LINEAR : D2D1_BITMAP_INTERPOLATION_MODE_NEAREST_NEIGHBOR;
	g_active->dc->DrawBitmap(bmp, dst, alpha, interp, src);
}

JNIEXPORT void JNICALL D2D_NATIVE(drawText)(JNIEnv* env, jclass, jlong, jstring text, jlong hFont, jfloat x, jfloat y, jint colorRef, jfloat alpha) {
	if (!g_active || !g_active->dc || !text) return;
	jsize len = env->GetStringLength(text);
	if (len == 0) return;

	IDWriteTextFormat* fmt = getTextFormat(reinterpret_cast<HFONT>(hFont));
	if (!fmt) return;

	const jchar* chars = env->GetStringChars(text, nullptr);
	if (!chars) return;

	D2D1_RECT_F layoutRect = D2D1::RectF(x, y, x + 100000.0f, y + 100000.0f);
	g_active->dc->DrawText(
		reinterpret_cast<const WCHAR*>(chars),
		static_cast<UINT32>(len),
		fmt,
		layoutRect,
		brushWithColor(colorRef, alpha));

	env->ReleaseStringChars(text, chars);
}

} // extern "C"
