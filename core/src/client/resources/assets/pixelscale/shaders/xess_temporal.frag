#version 330 core

// PixelScale Intel XeSS-Style Sub-Pixel Temporal Kernel Reconstruction
// Combines 5-tap Catmull-Rom Bicubic + Anisotropic Spatial Kernel with
// 3x3 Depth-Dilated Foreground Motion Vectors, Bicubic History Accumulation,
// and YCoCg Ellipsoidal Chroma-Tightened Variance Clipping.

uniform sampler2D uCurrentEasuTex;  // Directional spatial pass at native resolution
uniform sampler2D uRawWorldTex;     // Raw low-resolution world color buffer
uniform sampler2D uHistoryTex;      // Previous native-resolution temporal accumulation buffer
uniform sampler2D uFlowTex;         // Hybrid optical flow + 3D depth reprojection vector field
uniform sampler2D uDepthTex;        // Current world depth buffer
uniform sampler2D uHandMaskTex;     // Pixel-accurate first-person hand mask

uniform vec2 uInputSize;
uniform vec2 uOutputSize;
uniform int uHasHistory;
uniform int uHasFlowTex;
uniform int uUseDepthReproj;
uniform int uIsZZeroToOne;
uniform int uIsReverseZ;
uniform int uIsInterpolatedStep;
uniform int uJitterActive;
uniform int uHasHandMask;
uniform float uAlpha;
uniform float uStepDelta;
uniform vec2 uJitterOffset;         // Raw-world sub-pixel jitter offset in UV units
uniform float uReactiveStrength;

uniform mat4 uCurrInvProj;
uniform mat4 uCurrInvViewRot;
uniform mat4 uPrevViewRot;
uniform mat4 uPrevProj;
uniform vec3 uCameraDelta;

in vec2 vTexCoord;
out vec4 fragColor;

vec3 rgbToYCoCg(vec3 rgb) {
	float Y  = dot(rgb, vec3( 0.25, 0.50,  0.25));
	float Co = dot(rgb, vec3( 0.50, 0.00, -0.50));
	float Cg = dot(rgb, vec3(-0.25, 0.50, -0.25));
	return vec3(Y, Co, Cg);
}

vec3 yCoCgToRgb(vec3 ycocg) {
	float tmp = ycocg.x - ycocg.z;
	float r = tmp + ycocg.y;
	float g = ycocg.x + ycocg.z;
	float b = tmp - ycocg.y;
	return clamp(vec3(r, g, b), 0.0, 1.0);
}

float catmullRomWeight(float x) {
	float ax = abs(x);
	if (ax < 1.0) {
		return 0.5 * (3.0 * ax * ax * ax - 5.0 * ax * ax + 2.0);
	}
	if (ax < 2.0) {
		return 0.5 * (-ax * ax * ax + 5.0 * ax * ax - 8.0 * ax + 4.0);
	}
	return 0.0;
}

// Sub-pixel Catmull-Rom bicubic reconstruction with anti-ringing clamp on raw world texture
vec3 sampleWorldCatmullRom(vec2 uv) {
	vec2 invIn = 1.0 / max(uInputSize, vec2(1.0));
	vec2 pos = uv * uInputSize - 0.5;
	vec2 fp = floor(pos);
	vec2 f = pos - fp;
	vec2 centerUv = (fp + 0.5) * invIn;

	vec3 c00 = texture(uRawWorldTex, clamp(centerUv, 0.0, 1.0)).rgb;
	vec3 c10 = texture(uRawWorldTex, clamp(centerUv + vec2(invIn.x, 0.0), 0.0, 1.0)).rgb;
	vec3 c01 = texture(uRawWorldTex, clamp(centerUv + vec2(0.0, invIn.y), 0.0, 1.0)).rgb;
	vec3 c11 = texture(uRawWorldTex, clamp(centerUv + invIn, 0.0, 1.0)).rgb;
	vec3 min4 = min(min(c00, c10), min(c01, c11));
	vec3 max4 = max(max(c00, c10), max(c01, c11));

	float wx[4] = float[4](
		catmullRomWeight(1.0 + f.x),
		catmullRomWeight(f.x),
		catmullRomWeight(1.0 - f.x),
		catmullRomWeight(2.0 - f.x)
	);
	float wy[4] = float[4](
		catmullRomWeight(1.0 + f.y),
		catmullRomWeight(f.y),
		catmullRomWeight(1.0 - f.y),
		catmullRomWeight(2.0 - f.y)
	);

	// 5-lobe optimized 2D Catmull-Rom cross + core taps
	vec3 sum = vec3(0.0);
	float wSum = 0.0;
	for (int iy = -1; iy <= 2; iy++) {
		for (int ix = -1; ix <= 2; ix++) {
			if ((ix == -1 || ix == 2) && (iy == -1 || iy == 2)) {
				continue;
			}
			float w = wx[ix + 1] * wy[iy + 1];
			vec2 sUv = clamp(centerUv + vec2(float(ix), float(iy)) * invIn, 0.0, 1.0);
			sum += texture(uRawWorldTex, sUv).rgb * w;
			wSum += w;
		}
	}
	vec3 bicubic = sum / max(wSum, 1e-5);
	// Soft de-ringing clamp prevents overshoot halos on high-contrast pixel edges
	return mix(clamp(bicubic, min4, max4), bicubic, 0.22);
}

// 5-tap bicubic-sharpened history fetch to prevent multi-frame temporal softening
vec3 sampleHistoryBicubic(vec2 uv, vec2 texel) {
	vec2 pos = uv * uOutputSize - 0.5;
	vec2 fp = floor(pos);
	vec2 f = pos - fp;

	vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
	vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
	vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
	vec2 w3 = f * f * (-0.5 + 0.5 * f);

	vec2 w12 = w1 + w2;
	vec2 off12 = w2 / max(w12, vec2(1e-5));

	vec2 tc0  = clamp((fp - 0.5) * texel, 0.0, 1.0);
	vec2 tc3  = clamp((fp + 2.5) * texel, 0.0, 1.0);
	vec2 tc12 = clamp((fp + 0.5 + off12) * texel, 0.0, 1.0);

	float s0 = w12.x * w0.y;
	float s1 = w0.x  * w12.y;
	float s2 = w12.x * w12.y;
	float s3 = w3.x  * w12.y;
	float s4 = w12.x * w3.y;
	float norm = max(s0 + s1 + s2 + s3 + s4, 1e-5);

	vec3 c = texture(uHistoryTex, vec2(tc12.x, tc0.y)).rgb  * s0
	       + texture(uHistoryTex, vec2(tc0.x,  tc12.y)).rgb * s1
	       + texture(uHistoryTex, vec2(tc12.x, tc12.y)).rgb * s2
	       + texture(uHistoryTex, vec2(tc3.x,  tc12.y)).rgb * s3
	       + texture(uHistoryTex, vec2(tc12.x, tc3.y)).rgb  * s4;
	return clamp(c / norm, 0.0, 1.0);
}

// 3x3 foreground depth dilation so moving object edges track foreground velocity
vec2 findForegroundDepthUv(vec2 uv) {
	vec2 invIn = 1.0 / max(uInputSize, vec2(1.0));
	vec2 bestUv = uv;
	float bestDepth = texture(uDepthTex, uv).r;
	for (int dy = -1; dy <= 1; dy++) {
		for (int dx = -1; dx <= 1; dx++) {
			if (dx == 0 && dy == 0) continue;
			vec2 sUv = clamp(uv + vec2(float(dx), float(dy)) * invIn * 1.25, 0.0, 1.0);
			float d = texture(uDepthTex, sUv).r;
			bool closer = (uIsReverseZ != 0) ? (d > bestDepth) : (d < bestDepth);
			if (closer) {
				bestDepth = d;
				bestUv = sUv;
			}
		}
	}
	return bestUv;
}

vec2 computeCameraReprojFlow(vec2 uv, float depth) {
	bool isSky = (uIsReverseZ != 0) ? (depth <= 0.00015) : (depth >= 0.99985);
	float sampleDepth = isSky ? ((uIsReverseZ != 0) ? 0.001 : 0.999) : depth;
	float zNdc = (uIsZZeroToOne != 0) ? sampleDepth : (sampleDepth * 2.0 - 1.0);
	vec4 ndc = vec4(uv * 2.0 - 1.0, zNdc, 1.0);
	vec4 viewPos = uCurrInvProj * ndc;
	float wSafe = (abs(viewPos.w) > 1e-6) ? viewPos.w : 1e-6;
	viewPos /= wSafe;

	vec3 worldRelCurr = (uCurrInvViewRot * vec4(viewPos.xyz, 0.0)).xyz;
	vec3 worldRelPrev = isSky ? worldRelCurr : (worldRelCurr + uCameraDelta);

	vec3 viewPrev = (uPrevViewRot * vec4(worldRelPrev, 0.0)).xyz;
	vec4 clipPrev = uPrevProj * vec4(viewPrev, 1.0);
	if (clipPrev.w <= 1e-4) {
		return vec2(0.0);
	}
	vec2 uvPrev = (clipPrev.xy / clipPrev.w) * 0.5 + 0.5;
	return uvPrev - uv;
}

void main() {
	// uCurrentEasuTex is already unjittered (and Lanczos2-downsampled when supersampling > 100%)
	vec3 easuRgb = texture(uCurrentEasuTex, vTexCoord).rgb;
	bool isSupersampling = (uInputSize.x > uOutputSize.x * 1.01) || (uInputSize.y > uOutputSize.y * 1.01);
	vec3 currRgb = easuRgb;
	if (!isSupersampling) {
		vec3 catmullRgb = sampleWorldCatmullRom(clamp(vTexCoord + uJitterOffset, 0.0, 1.0));
		currRgb = mix(catmullRgb, easuRgb, 0.42);
	}

	if (uHasHistory == 0) {
		fragColor = vec4(currRgb, 1.0);
		return;
	}

	vec2 texel = 1.0 / max(uOutputSize, vec2(1.0));
	vec2 flowC2P = vec2(0.0);
	float flowConf = 0.88;

	float stepScale = (uStepDelta > 0.01) ? clamp(uStepDelta, 0.20, 1.0) : 1.0;
	vec2 dilatedUv = (uUseDepthReproj != 0) ? findForegroundDepthUv(vTexCoord) : vTexCoord;

	if (uHasFlowTex != 0) {
		vec4 fCenter = texture(uFlowTex, vTexCoord);
		vec4 fDilated = texture(uFlowTex, dilatedUv);
		vec4 f = (dot(fDilated.xy, fDilated.xy) > dot(fCenter.xy, fCenter.xy)) ? fDilated : fCenter;
		flowC2P = f.xy * stepScale;
		flowConf = f.z;
	} else if (uUseDepthReproj != 0) {
		float fgDepth = texture(uDepthTex, dilatedUv).r;
		flowC2P = computeCameraReprojFlow(vTexCoord, fgDepth) * stepScale;
	}

	float flowMag = length(flowC2P);
	if (any(isnan(flowC2P)) || any(isinf(flowC2P)) || flowMag > 0.30) {
		fragColor = vec4(currRgb, 1.0);
		return;
	}

	vec2 historyUv = vTexCoord + flowC2P;
	if (historyUv.x < 0.0 || historyUv.x > 1.0 || historyUv.y < 0.0 || historyUv.y > 1.0) {
		fragColor = vec4(currRgb, 1.0);
		return;
	}

	// Gaussian-weighted 3x3 statistical moments in YCoCg space
	vec3 m1 = vec3(0.0);
	vec3 m2 = vec3(0.0);
	float wTotal = 0.0;
	vec3 centerYcc = rgbToYCoCg(currRgb);
	vec3 crossMin = centerYcc;
	vec3 crossMax = centerYcc;

	for (int dy = -1; dy <= 1; dy++) {
		for (int dx = -1; dx <= 1; dx++) {
			vec2 sampleUv = clamp(vTexCoord + vec2(float(dx), float(dy)) * texel, 0.0, 1.0);
			vec3 sEasu = texture(uCurrentEasuTex, sampleUv).rgb;
			vec3 sYcc = rgbToYCoCg((dx == 0 && dy == 0) ? currRgb : mix(currRgb, sEasu, 0.75));
			float gw = (dx == 0 && dy == 0) ? 0.25 : ((abs(dx) + abs(dy) == 1) ? 0.125 : 0.0625);
			m1 += sYcc * gw;
			m2 += sYcc * sYcc * gw;
			wTotal += gw;
			if (abs(dx) + abs(dy) <= 1) {
				crossMin = min(crossMin, sYcc);
				crossMax = max(crossMax, sYcc);
			}
		}
	}

	vec3 mean = m1 / max(wTotal, 1e-5);
	vec3 stddev = sqrt(max(vec3(0.0), (m2 / max(wTotal, 1e-5)) - (mean * mean)));

	// Tighter chroma variance clipping (Co/Cg) eliminates colored ghost trails on shaders & particles;
	// relax luma box slightly when true projection jitter is active on static blocks so fine detail accumulates.
	float motionPixels = length(flowC2P * uOutputSize);
	float staticJitterBoost = (uJitterActive != 0) ? (1.0 - clamp(motionPixels / 2.5, 0.0, 1.0)) : 0.0;
	float baseGammaLuma = mix(1.08, 1.32, staticJitterBoost);
	float gammaLuma = mix(baseGammaLuma, 0.58, clamp(motionPixels / 14.0, 0.0, 1.0)) * mix(0.72, 1.0, flowConf);
	vec3 gamma = vec3(gammaLuma, gammaLuma * 0.72, gammaLuma * 0.72);
	vec3 boxMin = mix(crossMin, mean - gamma * stddev, 0.50);
	vec3 boxMax = mix(crossMax, mean + gamma * stddev, 0.50);

	// 5-tap bicubic history reconstruction
	vec3 histSharp = sampleHistoryBicubic(historyUv, texel);
	vec3 histYcc = rgbToYCoCg(histSharp);

	// Ellipsoidal intersection clipping toward current neighborhood mean
	vec3 clippedHistYcc = clamp(histYcc, boxMin, boxMax);

	float lumaDivergence = abs(histYcc.x - clippedHistYcc.x);
	float chromaDivergence = length(histYcc.yz - clippedHistYcc.yz);
	float highFreqChroma = length(stddev.yz);
	float reactiveMask = clamp((chromaDivergence * 6.0 + highFreqChroma * 2.4) * (0.5 + 0.5 * uReactiveStrength), 0.0, 0.88);
	float disocclusionFade = exp(-(lumaDivergence * 16.0 + chromaDivergence * 10.0)) * (1.0 - reactiveMask);
	float motionFade = (uJitterActive != 0)
		? mix(1.0, 0.50, clamp(motionPixels / 20.0, 0.0, 1.0))
		: (1.0 - smoothstep(1.5, 10.0, motionPixels));

	float baseAccum = mix(0.26, 0.62, staticJitterBoost);
	float historyWeight = baseAccum * disocclusionFade * motionFade * clamp(flowConf + 0.25, 0.0, 1.0);
	if (uIsInterpolatedStep != 0) {
		historyWeight *= (uJitterActive != 0) ? 0.55 : 0.25;
	}
	if (uHasHandMask != 0) {
		float handVal = texture(uHandMaskTex, vTexCoord).r;
		if (handVal > 0.35) {
			historyWeight = 0.0;
		} else if (handVal > 0.15 && (lumaDivergence > 0.010 || chromaDivergence > 0.010)) {
			historyWeight *= max(0.0, 1.0 - handVal * 2.5);
		}
	}

	vec3 accumYcc = mix(centerYcc, clippedHistYcc, historyWeight);
	fragColor = vec4(yCoCgToRgb(accumYcc), 1.0);
}
