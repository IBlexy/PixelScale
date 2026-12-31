#version 330 core

// PixelScale Multi-Rate (2x / 3x / 4x) Depth/Flow-Guided Frame Interpolation
// v1.2.0: Pixel-Accurate First-Person Hand Mask + Forward-Backward Consistency Disocclusion Repair
// + Sub-Pixel Jitter Compensation + Sub-Texel Contrast Restoration

uniform sampler2D uPrevTex;
uniform sampler2D uCurrTex;
uniform sampler2D uFlowTex;
uniform sampler2D uBackFlowTex;
uniform sampler2D uHandMaskCurrTex;
uniform sampler2D uHandMaskPrevTex;

uniform vec2 uTexelSize;            // 1.0 / world resolution
uniform vec2 uCurrJitterUv;         // Sub-pixel jitter offset in uCurrTex UV space
uniform vec2 uPrevJitterUv;         // Sub-pixel jitter offset in uPrevTex UV space
uniform float uAlpha;               // (0, 1): 0.5 for 2x; 0.333/0.667 for 3x; 0.25/0.50/0.75 for 4x
uniform float uConfidenceStrength;  // 0.0 .. 1.0 (higher = stricter single-frame crispness on occlusions)
uniform int uHasBackFlow;
uniform int uHasHandMask;
uniform int uStaticSceneBlend;
uniform int uDebugFlow;
uniform int uSkipSubTexelSharpen;

in vec2 vTexCoord;
out vec4 fragColor;

float luma(vec3 c) {
	return dot(c, vec3(0.299, 0.587, 0.114));
}

bool inBounds(vec2 uv) {
	return uv.x >= 0.0 && uv.x <= 1.0 && uv.y >= 0.0 && uv.y <= 1.0;
}

// Restores high-frequency pixel-art micro-contrast lost when sampling at fractional sub-texel UVs.
// Clamped strictly to the local 5-tap min/max neighborhood so it never introduces ringing or halos.
vec3 sampleCrisp(sampler2D tex, vec2 uv) {
	vec2 clampedUv = clamp(uv, 0.0, 1.0);
	vec3 c = texture(tex, clampedUv).rgb;
	if (uSkipSubTexelSharpen != 0) {
		return c;
	}
	vec2 safeTexel = max(uTexelSize, vec2(1.0 / 8192.0));

	vec2 f = fract(clampedUv / safeTexel - 0.5);
	vec2 sub = 4.0 * f * (1.0 - f);
	float subBlur = max(sub.x, sub.y);
	if (subBlur <= 0.25) {
		return c;
	}

	vec2 stepUv = safeTexel * 0.80;
	vec3 n = texture(tex, clamp(clampedUv + vec2(0.0, -stepUv.y), 0.0, 1.0)).rgb;
	vec3 s = texture(tex, clamp(clampedUv + vec2(0.0,  stepUv.y), 0.0, 1.0)).rgb;
	vec3 e = texture(tex, clamp(clampedUv + vec2( stepUv.x, 0.0), 0.0, 1.0)).rgb;
	vec3 w = texture(tex, clamp(clampedUv + vec2(-stepUv.x, 0.0), 0.0, 1.0)).rgb;

	vec3 mn = min(c, min(min(n, s), min(e, w)));
	vec3 mx = max(c, max(max(n, s), max(e, w)));
	vec3 avg = 0.25 * (n + s + e + w);

	// Dampen sharpening on low-contrast flat surfaces (snow, soft shadow penumbras) to avoid dither ringing
	float localContrast = smoothstep(0.02, 0.14, length(mx - mn));
	vec3 sharpened = c + (c - avg) * (0.28 * subBlur * localContrast);
	return clamp(sharpened, mn, mx);
}

void main() {
	vec2 baseCurrUv = clamp(vTexCoord + uCurrJitterUv, 0.0, 1.0);
	vec2 basePrevUv = clamp(vTexCoord + uPrevJitterUv, 0.0, 1.0);
	vec3 unwarpedCurr = texture(uCurrTex, baseCurrUv).rgb;
	vec3 unwarpedPrev = texture(uPrevTex, basePrevUv).rgb;

	// Smart GUI / menu power-saving bypass
	if (uStaticSceneBlend != 0) {
		fragColor = vec4(mix(unwarpedPrev, unwarpedCurr, uAlpha), 1.0);
		return;
	}

	vec4 flowData = texture(uFlowTex, vTexCoord);
	vec2 flowC2P = flowData.xy;
	float flowConf = flowData.z;
	bool isPureSky = flowData.w > 1.85;

	if (uDebugFlow != 0) {
		vec2 vis = flowC2P * 25.0;
		fragColor = vec4(clamp(vis.x * 0.5 + 0.5, 0.0, 1.0), clamp(vis.y * 0.5 + 0.5, 0.0, 1.0), flowConf, 1.0);
		return;
	}

	// Pixel-accurate first-person hand / held-item protection:
	// Never warp the player's sword, pickaxe, food, or shield with background 3D world motion vectors,
	// and keep the hand anchored strictly to handMaskCurr across all 2x/3x/4x steps so motion blur aligns cleanly.
	float handCurr = (uHasHandMask != 0) ? texture(uHandMaskCurrTex, vTexCoord).r : 0.0;
	float handPrev = (uHasHandMask != 0) ? texture(uHandMaskPrevTex, vTexCoord).r : 0.0;
	if (handCurr > 0.45) {
		if (handPrev > 0.45) {
			float handDiff = length(unwarpedCurr - unwarpedPrev);
			vec3 handCol = (handDiff < 0.20)
				? mix(unwarpedPrev, unwarpedCurr, uAlpha)
				: unwarpedCurr;
			fragColor = vec4(handCol, 1.0);
			return;
		}
		fragColor = vec4(unwarpedCurr, 1.0);
		return;
	}

	// Suppress extreme erratic vectors (e.g. teleport / sudden cut)
	float flowMag = length(flowC2P);
	if (any(isnan(flowC2P)) || any(isinf(flowC2P)) || flowMag > 0.35) {
		fragColor = vec4(unwarpedCurr, 1.0);
		return;
	}

	// Flow convention: pos_prev = pos_curr + flowC2P (velocity v = -flowC2P)
	vec2 uvPrev = vTexCoord + uAlpha * flowC2P;
	vec2 uvCurr = vTexCoord - (1.0 - uAlpha) * flowC2P;

	bool prevValid = inBounds(uvPrev);
	bool currValid = inBounds(uvCurr);

	// Guard BOTH warped endpoints against sampling the first-person hand into background pixels:
	// prevents ghost copies of the hand from leaking next to the hand before motion blur runs.
	if (uHasHandMask != 0) {
		float prevHandAtWarp = prevValid ? texture(uHandMaskPrevTex, uvPrev).r : 0.0;
		float currHandAtWarp = currValid ? texture(uHandMaskCurrTex, uvCurr).r : 0.0;
		bool hitPrevHand = prevHandAtWarp > 0.25;
		bool hitCurrHand = currHandAtWarp > 0.25;
		if ((hitPrevHand || !prevValid) && (hitCurrHand || !currValid)) {
			fragColor = vec4(unwarpedCurr, 1.0);
			return;
		}
		if (hitPrevHand) {
			fragColor = vec4(sampleCrisp(uCurrTex, uvCurr + uCurrJitterUv), 1.0);
			return;
		}
		if (hitCurrHand) {
			fragColor = vec4(sampleCrisp(uPrevTex, uvPrev + uPrevJitterUv), 1.0);
			return;
		}
	}

	// Pure-sky path: smoothly follow exact camera rotation on featureless sky, but fall through to normal
	// confidence-checked interpolation on volumetric cloud edges (Photon/Bliss) or water/fog seams.
	if (isPureSky) {
		if (prevValid && currValid) {
			vec3 skyPrev = texture(uPrevTex, clamp(uvPrev + uPrevJitterUv, 0.0, 1.0)).rgb;
			vec3 skyCurr = texture(uCurrTex, clamp(uvCurr + uCurrJitterUv, 0.0, 1.0)).rgb;
			if (length(skyPrev - skyCurr) < 0.055) {
				fragColor = vec4(mix(skyPrev, skyCurr, uAlpha), 1.0);
				return;
			}
		} else if (currValid) {
			fragColor = vec4(texture(uCurrTex, clamp(uvCurr + uCurrJitterUv, 0.0, 1.0)).rgb, 1.0);
			return;
		} else if (prevValid) {
			fragColor = vec4(texture(uPrevTex, clamp(uvPrev + uPrevJitterUv, 0.0, 1.0)).rgb, 1.0);
			return;
		} else {
			fragColor = vec4(unwarpedCurr, 1.0);
			return;
		}
	}

	float staticPenalty = length(unwarpedCurr - unwarpedPrev) * 1.50 + abs(luma(unwarpedCurr) - luma(unwarpedPrev)) * 1.35;

	// Near-zero motion / calm water guard: eliminate sub-pixel ripple jitter when camera is nearly stationary
	if (flowMag < 0.00045) {
		fragColor = vec4((handPrev > 0.35) ? unwarpedCurr : mix(unwarpedPrev, unwarpedCurr, uAlpha), 1.0);
		return;
	}

	if (!prevValid && !currValid) {
		fragColor = vec4(unwarpedCurr, 1.0);
		return;
	}
	if (!prevValid) {
		if (uHasHandMask == 0 && flowMag > 0.003 && staticPenalty < 0.05) {
			fragColor = vec4(mix(unwarpedPrev, unwarpedCurr, uAlpha), 1.0);
			return;
		}
		vec3 entered = sampleCrisp(uCurrTex, uvCurr + uCurrJitterUv);
		fragColor = vec4(entered, 1.0);
		return;
	}
	if (!currValid) {
		if (uHasHandMask == 0 && flowMag > 0.003 && staticPenalty < 0.05) {
			fragColor = vec4(mix(unwarpedPrev, unwarpedCurr, uAlpha), 1.0);
			return;
		}
		vec3 exited = sampleCrisp(uPrevTex, uvPrev + uPrevJitterUv);
		fragColor = vec4(exited, 1.0);
		return;
	}

	vec3 colPrev = sampleCrisp(uPrevTex, uvPrev + uPrevJitterUv);
	vec3 colCurr = sampleCrisp(uCurrTex, uvCurr + uCurrJitterUv);

	// Photometric agreement between backward-warped Prev and forward-warped Curr
	float colDiff = length(colPrev - colCurr);
	float lumaDiff = abs(luma(colPrev) - luma(colCurr));
	float matchPenalty = colDiff * 1.50 + lumaDiff * 1.35;

	// Static foreground fallback only when pixel-accurate hand mask is unavailable
	if (uHasHandMask == 0 && flowMag > 0.0025 && staticPenalty < 0.055 && matchPenalty > staticPenalty + 0.095) {
		fragColor = vec4(mix(unwarpedPrev, unwarpedCurr, uAlpha), 1.0);
		return;
	}

	// Bidirectional Forward-Backward Disocclusion Repair:
	// When an area behind a moving mob, Create contraption, or pillar is newly revealed in Curr (or newly
	// occluded in Curr), single-warp the unoccluded frame smoothly at uAlpha instead of ghosting or stuttering.
	if (uHasBackFlow != 0 && matchPenalty > 0.14) {
		vec2 fullPrevUv = vTexCoord + flowC2P;
		vec2 backFlowHere = texture(uBackFlowTex, vTexCoord).xy;
		float disocclTol = max(0.005, flowMag * 0.36);

		float fbFwdErr = inBounds(fullPrevUv)
			? length(flowC2P + texture(uBackFlowTex, fullPrevUv).xy)
			: 1.0;
		vec2 fullCurrFromBack = vTexCoord + backFlowHere;
		float fbBwdErr = inBounds(fullCurrFromBack)
			? length(backFlowHere + texture(uFlowTex, fullCurrFromBack).xy)
			: 1.0;

		if (fbFwdErr > disocclTol && fbBwdErr <= fbFwdErr * 0.72) {
			// Newly revealed in Curr (occluded in Prev) -> clean forward-warped Curr
			fragColor = vec4(colCurr, 1.0);
			return;
		}
		if (fbBwdErr > disocclTol && fbFwdErr <= fbBwdErr * 0.72) {
			// Visible in Prev, newly occluded in Curr -> clean backward-warped Prev
			fragColor = vec4(colPrev, 1.0);
			return;
		}
	}

	float strictness = mix(1.25, 2.65, uConfidenceStrength);
	float agreement = clamp(flowConf * exp(-matchPenalty * strictness), 0.0, 1.0);
	float blendWeight = smoothstep(0.18, 0.78, agreement);

	// Bidirectional blend when surfaces agree; non-ghosting fallback on disocclusions and reflections
	vec3 biWarped = mix(colPrev, colCurr, uAlpha);
	float staticConsistency = ((uHasHandMask != 0 && flowMag > 0.002) || handPrev > 0.35)
		? 0.0
		: (1.0 - smoothstep(0.08, 0.24, staticPenalty));
	vec3 fallbackCol = mix(colCurr, mix(unwarpedPrev, unwarpedCurr, uAlpha), staticConsistency);
	vec3 finalCol = mix(fallbackCol, biWarped, blendWeight);

	fragColor = vec4(finalCol, 1.0);
}
