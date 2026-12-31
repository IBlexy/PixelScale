#version 330 core

// PixelScale Per-Pixel Hand-Protected Motion Blur (OpenGL 3.3 Core & RenderPearl Vulkan)
// Runs strictly on the 3D world pass before GUI so HUD, chat, and crosshair stay 100% razor-sharp.
// Uses full-resolution analytical 3D camera velocity (blending optical flow only on moving objects),
// FPS/FG-normalized shutter exposure, and Interleaved Gradient Noise (IGN) jittered symmetric taps
// to eliminate discrete multi-image ghosting and frame-time stutter.

uniform sampler2D uInputTex;
uniform sampler2D uDepthTex;
uniform sampler2D uFlowTex;
uniform sampler2D uHandMaskTex;

uniform float uStrength;       // 0.0 .. 1.0
uniform float uVelocityScale;  // Shutter exposure scale normalized by real dt and FG multiplier
uniform int uHasFlowTex;
uniform int uUseDepthReproj;
uniform int uHasHandMask;
uniform int uIsZZeroToOne;
uniform int uIsReverseZ;

uniform mat4 uCurrInvProj;
uniform mat4 uCurrInvViewRot;
uniform mat4 uPrevViewRot;
uniform mat4 uPrevProj;
uniform vec3 uCameraDelta;

in vec2 vTexCoord;
out vec4 fragColor;

float interleavedGradientNoise(vec2 px) {
	return fract(52.9829189 * fract(dot(px, vec2(0.06711056, 0.00583715))));
}

vec2 computeCameraVelocity(vec2 uv) {
	float depth = texture(uDepthTex, uv).r;
	bool isSky = (uIsReverseZ != 0) ? (depth <= 0.00015) : (depth >= 0.99985);
	float sampleDepth = isSky ? ((uIsReverseZ != 0) ? 0.001 : 0.999) : depth;
	float zNdc = (uIsZZeroToOne != 0) ? sampleDepth : (sampleDepth * 2.0 - 1.0);
	vec4 ndc = vec4(uv * 2.0 - 1.0, zNdc, 1.0);
	vec4 viewPos = uCurrInvProj * ndc;
	float wSafe = (abs(viewPos.w) > 1e-6) ? viewPos.w : 1e-6;
	viewPos /= wSafe;

	// Iris depthtex0 writes first-person hand (including translucent glass/slime/glint) at HandRenderer.DEPTH=0.125
	// (|viewPos.z| ~ 0.05..0.06m), far closer than any valid world geometry; never blur such pixels.
	if (!isSky && abs(viewPos.z) < 0.10) {
		return vec2(0.0);
	}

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
	vec3 center = texture(uInputTex, vTexCoord).rgb;

	// Never blur the exact first-person hand / held weapon / item (G = exact core; R = 2px dilated exclusion)
	vec2 centerHand = (uHasHandMask != 0) ? texture(uHandMaskTex, vTexCoord).rg : vec2(0.0);
	if (centerHand.g > 0.25) {
		fragColor = vec4(center, 1.0);
		return;
	}

	vec2 vel = vec2(0.0);
	if (uUseDepthReproj != 0) {
		vel = computeCameraVelocity(vTexCoord);
		if (uHasFlowTex != 0) {
			vec4 flowData = texture(uFlowTex, vTexCoord);
			// Keep razor-smooth full-res analytical camera motion for terrain & sky;
			// blend optical flow only where high-confidence moving objects disagree with camera motion,
			// and suppress quarter-res flow bleed immediately around the hand silhouette.
			float movingObjMask = smoothstep(0.55, 0.85, flowData.z) * (1.0 - smoothstep(0.25, 0.65, flowData.w));
			float nearHandSuppress = (uHasHandMask != 0) ? smoothstep(0.05, 0.45, centerHand.r) : 0.0;
			vel = mix(vel, flowData.xy, movingObjMask * (1.0 - nearHandSuppress));
		}
	} else if (uHasFlowTex != 0) {
		vec4 flowData = texture(uFlowTex, vTexCoord);
		vel = flowData.xy * smoothstep(0.30, 0.70, flowData.z);
	}

	if (any(isnan(vel)) || any(isinf(vel))) {
		fragColor = vec4(center, 1.0);
		return;
	}

	// Softly reject only true teleports/dimension cuts (> 0.55 UV/real-frame), never fast flick turns
	float rawMag = length(vel);
	float cutFade = 1.0 - smoothstep(0.55, 0.85, rawMag);
	float velScale = (uVelocityScale > 0.01) ? uVelocityScale : 1.0;

	vec2 blurVec = vel * (uStrength * 0.45 * velScale * cutFade);
	float blurMag = length(blurVec);
	if (blurMag < 0.00035) {
		fragColor = vec4(center, 1.0);
		return;
	}

	// Smooth C-infinity rational saturation prevents hard clamp kinks on fast turns
	float maxBlur = 0.030;
	float compressedMag = (blurMag * maxBlur) / (blurMag + maxBlur);
	blurVec *= (compressedMag / blurMag);
	float blurFade = smoothstep(0.00035, 0.0014, compressedMag);
	if (uHasHandMask != 0 && centerHand.r > 0.65) {
		// Gently feather the 1px TAA/upscaled hand border without creating a blocky sharp halo
		blurFade *= (1.0 - smoothstep(0.65, 0.95, centerHand.r) * 0.55);
	}

	// IGN-jittered centered symmetric gather (7 taps for gentle motion, 11 taps for fast pans)
	float jitter = interleavedGradientNoise(gl_FragCoord.xy) - 0.5;
	int halfSteps = (compressedMag > 0.0055) ? 5 : 3;
	float invSteps = 1.0 / float(halfSteps);

	vec3 sum = center * 0.75;
	float wSum = 0.75;
	bool checkHand = (uHasHandMask != 0);

	for (int k = 1; k <= 5; k++) {
		if (k > halfSteps) break;
		float dPos = (float(k) - 0.5 + jitter) * invSteps;
		float dNeg = (float(k) - 0.5 - jitter) * invSteps;
		float wPos = 1.0 - dPos * 0.35;
		float wNeg = 1.0 - dNeg * 0.35;

		// Reject any gather tap overlapping the 2px dilated hand zone (R > 0.25) so bilinear
		// filtering on uInputTex never bleeds hand colors into the blurred background.
		vec2 uvPos = clamp(vTexCoord + blurVec * dPos, 0.0, 1.0);
		float bgPos = checkHand ? (1.0 - smoothstep(0.05, 0.25, texture(uHandMaskTex, uvPos).r)) : 1.0;
		if (bgPos > 0.01) {
			float w = wPos * bgPos;
			sum += texture(uInputTex, uvPos).rgb * w;
			wSum += w;
		}

		vec2 uvNeg = clamp(vTexCoord - blurVec * dNeg, 0.0, 1.0);
		float bgNeg = checkHand ? (1.0 - smoothstep(0.05, 0.25, texture(uHandMaskTex, uvNeg).r)) : 1.0;
		if (bgNeg > 0.01) {
			float w = wNeg * bgNeg;
			sum += texture(uInputTex, uvNeg).rgb * w;
			wSum += w;
		}
	}

	vec3 blurred = clamp(sum / max(wSum, 1e-5), 0.0, 1.0);
	fragColor = vec4(mix(center, blurred, blurFade), 1.0);
}
