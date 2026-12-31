#version 330 core

// PixelScale FSR 3-Style Motion-Compensated Temporal Super Resolution (TAAU + Anti-Shimmer)
// Combines EASU spatial reconstruction with 3D Depth / Optical-Flow reprojected history
// and YCoCg 3x3 Statistical Variance Clipping (Luminance Disocclusion Guard).

uniform sampler2D uCurrentEasuTex;  // Current frame reconstructed to native resolution via EASU
uniform sampler2D uHistoryTex;      // Previous native-resolution temporal accumulation buffer
uniform sampler2D uFlowTex;         // Hybrid optical flow + 3D depth reprojection vector field
uniform sampler2D uDepthTex;        // Current world depth buffer
uniform sampler2D uHandMaskTex;     // Pixel-accurate first-person hand mask

uniform vec2 uOutputSize;
uniform int uHasHistory;
uniform int uHasFlowTex;
uniform int uUseDepthReproj;
uniform int uIsZZeroToOne;
uniform int uIsReverseZ;
uniform int uIsInterpolatedStep;    // 1 when presenting an intermediate FG frame (0.25..0.75)
uniform int uJitterActive;          // 1 when true camera projection Halton(2,3) jitter was applied
uniform int uHasHandMask;           // 1 when uHandMaskTex is valid
uniform float uAlpha;               // Frame step alpha in (0, 1]
uniform float uStepDelta;           // Sub-step fraction 1.0 / activeFgMultiplier in (0, 1]
uniform vec2 uJitterOffset;         // Residual sub-pixel jitter offset in UV units (0 when EASU already unjittered)
uniform float uReactiveStrength;    // Auto-reactive mask strength for water, particles, and translucency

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

vec2 computeCameraReprojFlow(vec2 uv) {
	float depth = texture(uDepthTex, uv).r;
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
	vec2 unjitteredUv = clamp(vTexCoord + uJitterOffset, 0.0, 1.0);
	vec3 currRgb = texture(uCurrentEasuTex, unjitteredUv).rgb;
	if (uHasHistory == 0) {
		fragColor = vec4(currRgb, 1.0);
		return;
	}

	vec2 texel = 1.0 / max(uOutputSize, vec2(1.0));
	vec2 flowC2P = vec2(0.0);
	float flowConf = 0.85;

	float stepScale = (uStepDelta > 0.01) ? clamp(uStepDelta, 0.20, 1.0) : 1.0;
	if (uHasFlowTex != 0) {
		vec4 f = texture(uFlowTex, vTexCoord);
		flowC2P = f.xy * stepScale;
		flowConf = f.z;
	} else if (uUseDepthReproj != 0) {
		flowC2P = computeCameraReprojFlow(vTexCoord) * stepScale;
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

	// Compute 3x3 statistical moments (mean & std-dev) + cross min/max in YCoCg space
	vec3 m1 = vec3(0.0);
	vec3 m2 = vec3(0.0);
	vec3 centerYcc = rgbToYCoCg(currRgb);
	vec3 crossMin = centerYcc;
	vec3 crossMax = centerYcc;

	for (int dy = -1; dy <= 1; dy++) {
		for (int dx = -1; dx <= 1; dx++) {
			vec2 sampleUv = clamp(unjitteredUv + vec2(float(dx), float(dy)) * texel, 0.0, 1.0);
			vec3 sYcc = rgbToYCoCg(texture(uCurrentEasuTex, sampleUv).rgb);
			m1 += sYcc;
			m2 += sYcc * sYcc;
			if (abs(dx) + abs(dy) <= 1) {
				crossMin = min(crossMin, sYcc);
				crossMax = max(crossMax, sYcc);
			}
		}
	}

	vec3 mean = m1 / 9.0;
	vec3 stddev = sqrt(max(vec3(0.0), (m2 / 9.0) - (mean * mean)));

	// Tighten variance box during faster motion or lower optical-flow confidence (zero ghosting);
	// widen slightly on static sub-pixel jittered surfaces so 8-phase Halton detail converges cleanly.
	float motionPixels = length(flowC2P * uOutputSize);
	float staticJitterBoost = (uJitterActive != 0) ? (1.0 - clamp(motionPixels / 2.5, 0.0, 1.0)) : 0.0;
	float baseGamma = mix(1.15, 1.38, staticJitterBoost);
	float gamma = mix(baseGamma, 0.65, clamp(motionPixels / 16.0, 0.0, 1.0)) * mix(0.75, 1.0, flowConf);
	vec3 boxMin = mix(crossMin, mean - gamma * stddev, 0.55);
	vec3 boxMax = mix(crossMax, mean + gamma * stddev, 0.55);

	// Sample history with subtle 5-tap anti-blur unsharp compensation
	vec3 histRgb = texture(uHistoryTex, historyUv).rgb;
	vec3 hN = texture(uHistoryTex, clamp(historyUv + vec2(0.0, -texel.y), 0.0, 1.0)).rgb;
	vec3 hS = texture(uHistoryTex, clamp(historyUv + vec2(0.0,  texel.y), 0.0, 1.0)).rgb;
	vec3 hE = texture(uHistoryTex, clamp(historyUv + vec2( texel.x, 0.0), 0.0, 1.0)).rgb;
	vec3 hW = texture(uHistoryTex, clamp(historyUv + vec2(-texel.x, 0.0), 0.0, 1.0)).rgb;
	vec3 histSharp = clamp(histRgb + (histRgb - 0.25 * (hN + hS + hE + hW)) * 0.25, 0.0, 1.0);

	vec3 histYcc = rgbToYCoCg(histSharp);
	vec3 clippedHistYcc = clamp(histYcc, boxMin, boxMax);

	// Luminance & Auto-Reactive disocclusion mask (water, rain, glass, particles, first-person hand)
	float lumaDivergence = abs(histYcc.x - clippedHistYcc.x);
	float chromaDivergence = length(histYcc.yz - clippedHistYcc.yz);
	float highFreqChroma = length(stddev.yz);
	float reactiveMask = clamp((chromaDivergence * 5.5 + highFreqChroma * 2.2) * (0.5 + 0.5 * uReactiveStrength), 0.0, 0.85);
	float disocclusionFade = exp(-(lumaDivergence * 14.0 + chromaDivergence * 8.0)) * (1.0 - reactiveMask);
	float motionFade = (uJitterActive != 0)
		? mix(1.0, 0.55, clamp(motionPixels / 24.0, 0.0, 1.0))
		: (1.0 - smoothstep(1.5, 10.0, motionPixels));

	float baseAccum = mix(0.22, 0.56, staticJitterBoost);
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
