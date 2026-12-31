#version 330 core

// PixelScale Hybrid Motion Estimation Shader
// Combines analytical Depth + Camera-Relative Reprojection with Coarse-to-Fine Optical Flow (SAD)

uniform sampler2D uCurrTex;
uniform sampler2D uPrevTex;
uniform sampler2D uDepthTex;
uniform sampler2D uParentFlowTex;

uniform int uHasParentFlow;
uniform int uUseDepthReproj;
uniform int uUseOpticalFlow;
uniform int uIsZZeroToOne;
uniform int uIsReverseZ;
uniform int uSearchRadius;
uniform int uHasHandMask;

uniform vec2 uTexelSize;   // 1.0 / current pyramid level size
uniform vec2 uCurrJitterUv;
uniform vec2 uPrevJitterUv;
uniform mat4 uCurrInvProj;
uniform mat4 uCurrInvViewRot;
uniform mat4 uPrevViewRot;
uniform mat4 uPrevProj;
uniform vec3 uCameraDelta; // currCamPos - prevCamPos in camera-relative world units

in vec2 vTexCoord;
out vec4 fragColor; // xy = flow (curr UV -> prev UV), z = confidence [0..1], w = isCameraReproj

float luma(vec3 c) {
	return dot(c, vec3(0.299, 0.587, 0.114));
}

float patchLumaContrast(vec2 uv) {
	vec2 cUv = clamp(uv + uCurrJitterUv, 0.0, 1.0);
	float l0 = luma(texture(uCurrTex, cUv).rgb);
	float l1 = luma(texture(uCurrTex, clamp(cUv + vec2( uTexelSize.x, 0.0), 0.0, 1.0)).rgb);
	float l2 = luma(texture(uCurrTex, clamp(cUv - vec2( uTexelSize.x, 0.0), 0.0, 1.0)).rgb);
	float l3 = luma(texture(uCurrTex, clamp(cUv + vec2(0.0,  uTexelSize.y), 0.0, 1.0)).rgb);
	float l4 = luma(texture(uCurrTex, clamp(cUv - vec2(0.0,  uTexelSize.y), 0.0, 1.0)).rgb);
	float hi = max(l0, max(max(l1, l2), max(l3, l4)));
	float lo = min(l0, min(min(l1, l2), min(l3, l4)));
	return hi - lo;
}

// The current five taps are identical for every candidate at this fragment.
vec3 currPatch[5];
vec2 patchOffset(int i) {
	if (i == 0) return vec2(0.0);
	if (i == 1) return vec2(uTexelSize.x, 0.0);
	if (i == 2) return vec2(-uTexelSize.x, 0.0);
	return vec2(0.0, i == 3 ? uTexelSize.y : -uTexelSize.y);
}

float patchSad(vec2 uv, vec2 flow) {
	vec2 prevUv = uv + flow + uPrevJitterUv;
	if (prevUv.x < 0.0 || prevUv.x > 1.0 || prevUv.y < 0.0 || prevUv.y > 1.0) {
		return 2.0;
	}
	float err = 0.0;
	for (int i = 0; i < 5; i++) {
		vec3 c = currPatch[i];
		vec3 p = texture(uPrevTex, prevUv + patchOffset(i)).rgb;
		vec3 d = abs(c - p);
		err += (d.r + d.g * 1.5 + d.b) * 0.2857 + abs(luma(c) - luma(p)) * 0.5;
	}
	return err * 0.2;
}

bool isSkyDepth(float depth) {
	// Reverse-Z (MC 26.2+) clears sky to depth = 0.0; Classic OpenGL clears sky to depth = 1.0
	return (uIsReverseZ != 0) ? (depth <= 0.00015) : (depth >= 0.99985);
}

vec2 computeReprojFlowAtDepth(vec2 uv, float depth, bool useTranslation) {
	bool isSky = isSkyDepth(depth);
	float sampleDepth = isSky ? ((uIsReverseZ != 0) ? 0.001 : 0.999) : depth;
	float zNdc = (uIsZZeroToOne != 0) ? sampleDepth : (sampleDepth * 2.0 - 1.0);
	vec4 ndc = vec4(uv * 2.0 - 1.0, zNdc, 1.0);
	vec4 viewPos = uCurrInvProj * ndc;
	float wSafe = (abs(viewPos.w) > 1e-6) ? viewPos.w : 1e-6;
	viewPos /= wSafe;

	vec3 worldRelCurr = (uCurrInvViewRot * vec4(viewPos.xyz, 0.0)).xyz;
	vec3 worldRelPrev = (!useTranslation || isSky) ? worldRelCurr : (worldRelCurr + uCameraDelta);

	vec3 viewPrev = (uPrevViewRot * vec4(worldRelPrev, 0.0)).xyz;
	vec4 clipPrev = uPrevProj * vec4(viewPrev, 1.0);
	if (clipPrev.w <= 1e-4) {
		return vec2(0.0);
	}
	vec2 uvPrev = (clipPrev.xy / clipPrev.w) * 0.5 + 0.5;
	return uvPrev - uv;
}

void main() {
	for (int i = 0; i < 5; i++) {
		currPatch[i] = texture(uCurrTex, clamp(vTexCoord + uCurrJitterUv + patchOffset(i), 0.0, 1.0)).rgb;
	}
	vec2 bestFlow = vec2(0.0);
	float zeroErr = patchSad(vTexCoord, bestFlow);
	float bestErr = zeroErr;
	float camTag = 0.0;
	bool lockedStatic = false;

	// Candidate 1: Analytical camera reprojection from depth + view/proj matrices
	if (uUseDepthReproj != 0) {
		float dC = texture(uDepthTex, vTexCoord).r;
		float dE = texture(uDepthTex, clamp(vTexCoord + vec2(uTexelSize.x, 0.0), 0.0, 1.0)).r;
		float dW = texture(uDepthTex, clamp(vTexCoord - vec2(uTexelSize.x, 0.0), 0.0, 1.0)).r;
		float dN = texture(uDepthTex, clamp(vTexCoord + vec2(0.0, uTexelSize.y), 0.0, 1.0)).r;
		float dS = texture(uDepthTex, clamp(vTexCoord - vec2(0.0, uTexelSize.y), 0.0, 1.0)).r;
		bool pureSky = isSkyDepth(dC) && isSkyDepth(dE) && isSkyDepth(dW) && isSkyDepth(dN) && isSkyDepth(dS);

		vec2 rotFlow = computeReprojFlowAtDepth(vTexCoord, dC, false);
		bool rotValid = !any(isnan(rotFlow)) && !any(isinf(rotFlow)) && length(rotFlow) < 0.48;

		// Lock verified sky pixels to exact camera rotation; reject high-SAD mismatches (e.g. underwater fog,
		// un-depthed translucent water surfaces, particles, hand silhouettes, or textured Distant Horizons LOD terrain).
		bool texturedSkyLod = false;
		if (pureSky && rotValid) {
			vec2 rotPrevUv = vTexCoord + rotFlow;
			bool rotInBounds = rotPrevUv.x >= 0.0 && rotPrevUv.x <= 1.0 && rotPrevUv.y >= 0.0 && rotPrevUv.y <= 1.0;
			if (!rotInBounds) {
				// Fall through to camFlow below so off-screen rotated volumetric clouds (Photon/Bliss) receive w = 1.0
				// single-warp entry/exit instead of w = 2.0 pure-sky blending at screen borders.
				if (uHasHandMask == 0 && zeroErr <= 0.018) {
					lockedStatic = true;
				}
			} else {
				float rotErr = patchSad(vTexCoord, rotFlow);
				float skyContrast = patchLumaContrast(vTexCoord);
				texturedSkyLod = skyContrast >= 0.035;
				bool handOverSky = (uHasHandMask == 0)
					&& (length(rotFlow) > 0.004)
					&& (zeroErr < 0.018)
					&& (rotErr > zeroErr * 2.2 + 0.055);
				if (handOverSky) {
					lockedStatic = true;
				} else if (!texturedSkyLod && rotErr < 0.012 && rotErr <= zeroErr + 0.004) {
					// Lock only genuinely smooth/featureless sky; textured Distant Horizons LOD mountains and
					// volumetric cloud silhouettes refine their true motion vector via optical flow below.
					fragColor = vec4(rotFlow, 1.0, 2.0);
					return;
				} else if (rotErr < bestErr) {
					bestErr = rotErr;
					bestFlow = rotFlow;
					camTag = clamp(1.0 - rotErr * 4.5, 0.0, texturedSkyLod ? 0.60 : 1.0);
				}
			}
		}

		vec2 camFlow = computeReprojFlowAtDepth(vTexCoord, dC, true);
		bool camValid = !any(isnan(camFlow)) && !any(isinf(camFlow)) && length(camFlow) < 0.48;
		if (camValid) {
			vec2 camPrevUv = vTexCoord + camFlow;
			bool camPrevInBounds = camPrevUv.x >= 0.0 && camPrevUv.x <= 1.0 && camPrevUv.y >= 0.0 && camPrevUv.y <= 1.0;
			if (!camPrevInBounds) {
				// 3D world surface rotated into view from off-screen between Prev and Curr.
				// Preserve exact 3D camera motion vector (never collapse flat snow/mountains at screen edges to 0).
				if (uHasHandMask != 0 || zeroErr > 0.018) {
					fragColor = vec4(camFlow, 0.88, 1.0);
					return;
				}
				lockedStatic = lockedStatic || ((length(camFlow) > 0.004) && (zeroErr < 0.018));
			} else {
				float camLen = length(camFlow);
				float camErr = (camLen < 0.0001) ? zeroErr : patchSad(vTexCoord, camFlow);
				bool isStaticForeground = (uHasHandMask == 0)
					&& (camLen > 0.004)
					&& (zeroErr < 0.018)
					&& (camErr > zeroErr * 2.2 + 0.045);
				if (isStaticForeground) {
					lockedStatic = true;
				}
				float camBonus = (camErr < 0.028) ? 0.0015 : 0.0;
				if (!isStaticForeground && camErr < bestErr + camBonus) {
					bestErr = camErr;
					bestFlow = camFlow;
					camTag = clamp(1.0 - camErr * 4.5, 0.0, texturedSkyLod ? 0.60 : 1.0);
				}
			}

			// Reflection-aware reprojection candidates for translucent water surfaces (skip when opaque 3D surface already matched)
			if (!lockedStatic && bestErr >= 0.022 && rotValid && length(camFlow - rotFlow) > 0.0008) {
				vec2 reflCands[2] = vec2[2](rotFlow, mix(rotFlow, camFlow, 0.45));
				for (int i = 0; i < 2; i++) {
					vec2 rf = reflCands[i];
					vec2 rPrev = vTexCoord + rf;
					if (rPrev.x >= 0.0 && rPrev.x <= 1.0 && rPrev.y >= 0.0 && rPrev.y <= 1.0) {
						float rErr = patchSad(vTexCoord, rf);
						if (rErr + 0.003 < bestErr) {
							bestErr = rErr;
							bestFlow = rf;
							camTag = clamp(1.0 - rErr * 4.5, 0.0, 1.0);
						}
					}
				}
			}
		}
	}

	// Candidate 2: Parent pyramid level flow (and 4 neighbors for discontinuity recovery)
	if (uHasParentFlow != 0) {
		vec2 pOff = uTexelSize * 2.0;
		vec4 cand0 = texture(uParentFlowTex, vTexCoord);
		vec4 cand1 = texture(uParentFlowTex, vTexCoord + vec2( pOff.x, 0.0));
		vec4 cand2 = texture(uParentFlowTex, vTexCoord + vec2(-pOff.x, 0.0));
		vec4 cand3 = texture(uParentFlowTex, vTexCoord + vec2(0.0,  pOff.y));
		vec4 cand4 = texture(uParentFlowTex, vTexCoord + vec2(0.0, -pOff.y));
		vec4 cands[5] = vec4[5](cand0, cand1, cand2, cand3, cand4);
		float acceptScale = lockedStatic ? 0.80 : 1.0;
		for (int i = 0; i < 5; i++) {
			if (cands[i].w > 1.5) {
				continue;
			}
			float e = patchSad(vTexCoord, cands[i].xy);
			if (e < bestErr * acceptScale) {
				bestErr = e;
				bestFlow = cands[i].xy;
				camTag = max(camTag * 0.5, min(cands[i].w, 1.0) * clamp(1.0 - e * 4.5, 0.0, 1.0));
			}
		}
	}

	// Local refinement search around current best flow.
	// Skip brute-force search when 3D analytical camera reprojection already matched static world terrain.
	bool analyticalExactMatch = (uUseDepthReproj != 0) && (bestErr < 0.022) && (camTag > 0.72);
	if (uUseOpticalFlow != 0 && uSearchRadius > 0 && !analyticalExactMatch) {
		vec2 safeTexel = max(uTexelSize, vec2(1.0 / 8192.0));
		vec2 centerFlow = bestFlow;
		bool analyticalCloseMatch = (uUseDepthReproj != 0) && (bestErr < 0.055) && (camTag > 0.45);
		if (analyticalCloseMatch) {
			vec2 cardDirs[4] = vec2[4](
				vec2( uTexelSize.x, 0.0),
				vec2(-uTexelSize.x, 0.0),
				vec2(0.0,  uTexelSize.y),
				vec2(0.0, -uTexelSize.y)
			);
			for (int i = 0; i < 4; i++) {
				vec2 tryFlow = centerFlow + cardDirs[i];
				float e = patchSad(vTexCoord, tryFlow) + 0.0085;
				if (e < bestErr) {
					bestErr = e;
					bestFlow = tryFlow;
				}
			}
		} else {
			int r = uSearchRadius;
			for (int dy = -r; dy <= r; dy++) {
				for (int dx = -r; dx <= r; dx++) {
					if (dx == 0 && dy == 0) continue;
					vec2 tryFlow = centerFlow + vec2(float(dx), float(dy)) * uTexelSize;
					float reg = length((tryFlow - centerFlow) / safeTexel) * 0.0085;
					if (reg >= bestErr) continue;
					float e = patchSad(vTexCoord, tryFlow) + reg;
					if (e < bestErr) {
						bestErr = e;
						bestFlow = tryFlow;
					}
				}
			}
			// Sub-texel half-step refinement for extra sharpness on moderately matched moving surfaces
			if (bestErr > 0.0045 && bestErr < 0.14) {
				vec2 halfStep = uTexelSize * 0.5;
				vec2 subDirs[4] = vec2[4](
					vec2( halfStep.x, 0.0),
					vec2(-halfStep.x, 0.0),
					vec2(0.0,  halfStep.y),
					vec2(0.0, -halfStep.y)
				);
				vec2 subBase = bestFlow;
				for (int i = 0; i < 4; i++) {
					vec2 tryFlow = subBase + subDirs[i];
					float e = patchSad(vTexCoord, tryFlow) + 0.0045;
					if (e < bestErr) {
						bestErr = e;
						bestFlow = tryFlow;
					}
				}
			}
		}
	}

	// Higher baseline confidence when validated by 3D camera depth reprojection (<= 1.0 preserves sky tag uniqueness)
	camTag = clamp(camTag, 0.0, 1.0);
	float errScale = mix(3.1, 2.3, camTag);
	float minConf = camTag * 0.22;
	float confidence = clamp(1.0 - bestErr * errScale, minConf, 1.0);
	fragColor = vec4(bestFlow, confidence, camTag);
}
