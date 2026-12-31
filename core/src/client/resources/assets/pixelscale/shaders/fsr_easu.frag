#version 330 core

// AMD FidelityFX Super Resolution 1.0 - EASU (Edge-Adaptive Spatial Upsampling)
// Clean GLSL 330 Core implementation operating on RGB texture input.

uniform sampler2D uInputTex;
uniform vec2 uInputSize;
uniform vec2 uOutputSize;
uniform vec2 uJitterOffset;

in vec2 vTexCoord;
out vec4 fragColor;

float APrxLoRcpF1(float a) {
	return 1.0 / max(a, 1e-6);
}

float APrxLoRsqF1(float a) {
	return inversesqrt(max(a, 1e-6));
}

void FsrEasuTap(
	inout vec3 aC,
	inout float aW,
	vec2 off,
	vec2 dir,
	vec2 len,
	float lob,
	float clp,
	vec3 c
) {
	vec2 v;
	v.x = (off.x * dir.x) + (off.y * dir.y);
	v.y = (off.x * (-dir.y)) + (off.y * dir.x);
	v *= len;
	float d2 = v.x * v.x + v.y * v.y;
	d2 = min(d2, clp);
	// Lanczos2-like window approximation: ((2/5)*d2 - 1)^2 * (1/4) -> fast negative lobe
	float wB = (2.0 / 5.0) * d2 - 1.0;
	float wA = lob * d2 - 1.0;
	wB *= wB;
	wA *= wA;
	wB = (25.0 / 16.0) * wB - (25.0 / 16.0 - 1.0);
	float w = wB * wA;
	aC += c * w;
	aW += w;
}

void FsrEasuSet(
	inout vec2 dir,
	inout float len,
	vec2 pp,
	bool biS, bool biT, bool biU, bool biV,
	float lA, float lB, float lC, float lD, float lE
) {
	float w = 0.0;
	if (biS) w = (1.0 - pp.x) * (1.0 - pp.y);
	if (biT) w = pp.x * (1.0 - pp.y);
	if (biU) w = (1.0 - pp.x) * pp.y;
	if (biV) w = pp.x * pp.y;

	float dc = lD - lC;
	float cb = lC - lB;
	float lenX = max(abs(dc), abs(cb));
	lenX = APrxLoRcpF1(lenX);
	float dirX = lD - lB;
	dir.x += dirX * w;
	lenX = clamp(abs(dirX) * lenX, 0.0, 1.0);
	lenX *= lenX;
	len += lenX * w;

	float ec = lE - lC;
	float ca = lC - lA;
	float lenY = max(abs(ec), abs(ca));
	lenY = APrxLoRcpF1(lenY);
	float dirY = lE - lA;
	dir.y += dirY * w;
	lenY = clamp(abs(dirY) * lenY, 0.0, 1.0);
	lenY *= lenY;
	len += lenY * w;
}

float lanczos2Weight(float x) {
	float ax = abs(x);
	if (ax < 1e-4) {
		return 1.0;
	}
	if (ax >= 2.0) {
		return 0.0;
	}
	float pix = 3.14159265 * ax;
	return (sin(pix) / pix) * (sin(pix * 0.5) / (pix * 0.5));
}

void main() {
	vec2 invInput = 1.0 / max(uInputSize, vec2(1.0));
	vec2 sampleUv = clamp(vTexCoord + uJitterOffset, 0.0, 1.0);
	vec2 ratio = uInputSize / max(uOutputSize, vec2(1.0));

	// Supersampling (SSAA 125%-200%): subpixel-aligned Lanczos-2 downsample.
	// Inner taps at +-0.25 output px stay strictly inside the output pixel footprint
	// (hitting exact unblurred input texel centers at 200% SSAA), while outer taps at +-1.25
	// supply Lanczos-2 negative micro-contrast lobes with controlled anti-ringing margin.
	if (ratio.x > 1.01 || ratio.y > 1.01) {
		vec2 outStepUv = ratio * invInput;
		vec3 sum = vec3(0.0);
		float wSum = 0.0;
		vec3 min4 = vec3(1.0);
		vec3 max4 = vec3(0.0);
		for (int iy = 0; iy < 4; iy++) {
			float dy = (iy == 0) ? -1.25 : ((iy == 1) ? -0.25 : ((iy == 2) ? 0.25 : 1.25));
			float wy = lanczos2Weight(dy);
			for (int ix = 0; ix < 4; ix++) {
				float dx = (ix == 0) ? -1.25 : ((ix == 1) ? -0.25 : ((ix == 2) ? 0.25 : 1.25));
				float w = lanczos2Weight(dx) * wy;
				vec2 uv = clamp(sampleUv + vec2(dx, dy) * outStepUv, 0.0, 1.0);
				vec3 tap = texture(uInputTex, uv).rgb;
				sum += tap * w;
				wSum += w;
				if ((ix == 1 || ix == 2) && (iy == 1 || iy == 2)) {
					min4 = min(min4, tap);
					max4 = max(max4, tap);
				}
			}
		}
		vec3 resolved = clamp(sum / max(wSum, 1e-5), 0.0, 1.0);
		vec3 margin = (max4 - min4) * 0.15;
		vec3 clamped = clamp(resolved, max(vec3(0.0), min4 - margin), min(vec3(1.0), max4 + margin));
		fragColor = vec4(mix(clamped, resolved, 0.45), 1.0);
		return;
	}

	vec2 pos = sampleUv * uInputSize - 0.5;
	vec2 fp = floor(pos);
	vec2 pp = pos - fp;

	vec2 p0 = (fp + 0.5) * invInput;

	// Fetch 12-tap cross neighborhood around fp (b,c,e,f,g,h,i,j,k,l,n,o)
	// Row -1: b(0,-1), c(1,-1)
	// Row  0: e(-1,0), f(0,0), g(1,0), h(2,0)
	// Row +1: i(-1,1), j(0,1), k(1,1), l(2,1)
	// Row +2: n(0,2),  o(1,2)
	vec3 b = textureOffset(uInputTex, p0, ivec2( 0, -1)).rgb;
	vec3 c = textureOffset(uInputTex, p0, ivec2( 1, -1)).rgb;
	vec3 e = textureOffset(uInputTex, p0, ivec2(-1,  0)).rgb;
	vec3 f = textureOffset(uInputTex, p0, ivec2( 0,  0)).rgb;
	vec3 g = textureOffset(uInputTex, p0, ivec2( 1,  0)).rgb;
	vec3 h = textureOffset(uInputTex, p0, ivec2( 2,  0)).rgb;
	vec3 i = textureOffset(uInputTex, p0, ivec2(-1,  1)).rgb;
	vec3 j = textureOffset(uInputTex, p0, ivec2( 0,  1)).rgb;
	vec3 k = textureOffset(uInputTex, p0, ivec2( 1,  1)).rgb;
	vec3 l = textureOffset(uInputTex, p0, ivec2( 2,  1)).rgb;
	vec3 n = textureOffset(uInputTex, p0, ivec2( 0,  2)).rgb;
	vec3 o = textureOffset(uInputTex, p0, ivec2( 1,  2)).rgb;
	vec3 min4 = min(min(f, g), min(j, k));
	vec3 max4 = max(max(f, g), max(j, k));

	// Final EASU clamp collapses to this exact color on a flat footprint.
	if (all(equal(min4, max4))) {
		fragColor = vec4(min4, 1.0);
		return;
	}

	// Approximate perceptual luma (G*0.5 + R*0.25 + B*0.25, matching FidelityFX)
	float bL = b.g * 0.5 + (b.r + b.b) * 0.25;
	float cL = c.g * 0.5 + (c.r + c.b) * 0.25;
	float eL = e.g * 0.5 + (e.r + e.b) * 0.25;
	float fL = f.g * 0.5 + (f.r + f.b) * 0.25;
	float gL = g.g * 0.5 + (g.r + g.b) * 0.25;
	float hL = h.g * 0.5 + (h.r + h.b) * 0.25;
	float iL = i.g * 0.5 + (i.r + i.b) * 0.25;
	float jL = j.g * 0.5 + (j.r + j.b) * 0.25;
	float kL = k.g * 0.5 + (k.r + k.b) * 0.25;
	float lL = l.g * 0.5 + (l.r + l.b) * 0.25;
	float nL = n.g * 0.5 + (n.r + n.b) * 0.25;
	float oL = o.g * 0.5 + (o.r + o.b) * 0.25;

	vec2 dir = vec2(0.0);
	float len = 0.0;
	FsrEasuSet(dir, len, pp, true,  false, false, false, bL, eL, fL, gL, jL);
	FsrEasuSet(dir, len, pp, false, true,  false, false, cL, fL, gL, hL, kL);
	FsrEasuSet(dir, len, pp, false, false, true,  false, fL, iL, jL, kL, nL);
	FsrEasuSet(dir, len, pp, false, false, false, true,  gL, jL, kL, lL, oL);

	vec2 dir2 = dir * dir;
	float dirR = dir2.x + dir2.y;
	bool zro = dirR < (1.0 / 32768.0);
	dirR = APrxLoRsqF1(dirR);
	dir = zro ? vec2(1.0, 0.0) : dir * dirR;

	len = len * 0.5;
	len *= len;

	float stretch = (dir.x * dir.x + dir.y * dir.y) * APrxLoRcpF1(max(abs(dir.x), abs(dir.y)));
	vec2 len2 = vec2(1.0 + (stretch - 1.0) * len, 1.0 - 0.5 * len);

	float lob = 0.5 + ((1.0 / 4.0 - 0.04) - 0.5) * len;
	float clp = APrxLoRcpF1(lob);

	// Anti-ringing bounds from the 4 bilinear center taps
	vec3 aC = vec3(0.0);
	float aW = 0.0;
	FsrEasuTap(aC, aW, vec2( 0.0, -1.0) - pp, dir, len2, lob, clp, b);
	FsrEasuTap(aC, aW, vec2( 1.0, -1.0) - pp, dir, len2, lob, clp, c);
	FsrEasuTap(aC, aW, vec2(-1.0,  1.0) - pp, dir, len2, lob, clp, i);
	FsrEasuTap(aC, aW, vec2( 0.0,  1.0) - pp, dir, len2, lob, clp, j);
	FsrEasuTap(aC, aW, vec2( 0.0,  0.0) - pp, dir, len2, lob, clp, f);
	FsrEasuTap(aC, aW, vec2(-1.0,  0.0) - pp, dir, len2, lob, clp, e);
	FsrEasuTap(aC, aW, vec2( 1.0,  0.0) - pp, dir, len2, lob, clp, g);
	FsrEasuTap(aC, aW, vec2( 2.0,  0.0) - pp, dir, len2, lob, clp, h);
	FsrEasuTap(aC, aW, vec2( 1.0,  1.0) - pp, dir, len2, lob, clp, k);
	FsrEasuTap(aC, aW, vec2( 2.0,  1.0) - pp, dir, len2, lob, clp, l);
	FsrEasuTap(aC, aW, vec2( 0.0,  2.0) - pp, dir, len2, lob, clp, n);
	FsrEasuTap(aC, aW, vec2( 1.0,  2.0) - pp, dir, len2, lob, clp, o);

	vec3 pix = clamp(aC / max(aW, 1e-6), min4, max4);
	fragColor = vec4(pix, 1.0);
}
