#version 330 core

// AMD FidelityFX Super Resolution 1.0 - RCAS (Robust Contrast Adaptive Sharpening)

uniform sampler2D uInputTex;
uniform float uSharpness; // 0.0 (no sharpening) .. 1.0 (maximum sharpening)

in vec2 vTexCoord;
out vec4 fragColor;

#define FSR_RCAS_LIMIT (0.25 - (1.0 / 16.0))

void main() {
	vec3 b = textureOffset(uInputTex, vTexCoord, ivec2( 0, -1)).rgb;
	vec3 d = textureOffset(uInputTex, vTexCoord, ivec2(-1,  0)).rgb;
	vec3 e = texture(uInputTex, vTexCoord).rgb;
	vec3 f = textureOffset(uInputTex, vTexCoord, ivec2( 1,  0)).rgb;
	vec3 h = textureOffset(uInputTex, vTexCoord, ivec2( 0,  1)).rgb;

	if (uSharpness <= 0.001) {
		fragColor = vec4(e, 1.0);
		return;
	}

	float bL = b.g + 0.5 * (b.r + b.b);
	float dL = d.g + 0.5 * (d.r + d.b);
	float eL = e.g + 0.5 * (e.r + e.b);
	float fL = f.g + 0.5 * (f.r + f.b);
	float hL = h.g + 0.5 * (h.r + h.b);

	// Noise detection
	float nz = 0.25 * (bL + dL + fL + hL) - eL;
	float rangeL = max(max(max(bL, dL), max(fL, hL)), eL) - min(min(min(bL, dL), min(fL, hL)), eL);
	nz = clamp(abs(nz) / max(rangeL, 1e-5), 0.0, 1.0);
	nz = -0.5 * nz + 1.0;

	vec3 mn4 = min(min(b, d), min(f, h));
	vec3 mx4 = max(max(b, d), max(f, h));

	// Max and min weights to avoid clipping [0, 1]
	vec3 hitMin = mn4 / max(4.0 * mx4, vec3(1e-5));
	vec3 hitMax = (1.0 - mx4) / min(4.0 * mn4 - 4.0, vec3(-1e-5));
	vec3 lobe = max(-hitMin, hitMax);

	float sharpStops = (1.0 - clamp(uSharpness, 0.0, 1.0)) * 2.0;
	float sharpScale = exp2(-sharpStops);

	float maxLobe = max(lobe.r, max(lobe.g, lobe.b));
	float w = max(-FSR_RCAS_LIMIT, min(maxLobe, 0.0)) * sharpScale * nz;

	float rcpWeight = 1.0 / (4.0 * w + 1.0);
	vec3 color = (w * (b + d + f + h) + e) * rcpWeight;

	fragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}
