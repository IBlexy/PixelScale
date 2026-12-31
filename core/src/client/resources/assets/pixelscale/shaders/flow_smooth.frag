#version 330 core

// Edge-aware joint bilateral filter to clean optical flow without bleeding across object boundaries

uniform sampler2D uFlowTex;
uniform sampler2D uCurrTex;
uniform sampler2D uBackFlowTex;
uniform vec2 uFlowTexelSize;
uniform int uHasBackFlow;

in vec2 vTexCoord;
out vec4 fragColor;

void main() {
	vec4 centerFlow = texture(uFlowTex, vTexCoord);
	if (centerFlow.w > 1.5) {
		fragColor = centerFlow;
		return;
	}

	vec3 centerCol = texture(uCurrTex, vTexCoord).rgb;

	vec2 sumFlow = vec2(0.0);
	float sumConf = 0.0;
	float sumW = 0.0;

	for (int dy = -1; dy <= 1; dy++) {
		for (int dx = -1; dx <= 1; dx++) {
			vec2 uv = vTexCoord + vec2(float(dx), float(dy)) * uFlowTexelSize;
			vec4 f = texture(uFlowTex, uv);
			if (f.w > 1.5) {
				continue;
			}
			vec3 c = texture(uCurrTex, uv).rgb;
			float colDiff = length(c - centerCol);
			float flowDiff = length(f.xy - centerFlow.xy);
			float w = exp(-colDiff * 14.0 - flowDiff * 45.0) * (0.25 + f.z);
			sumFlow += f.xy * w;
			sumConf += f.z * w;
			sumW += w;
		}
	}

	vec2 filteredFlow = (sumW > 1e-5) ? (sumFlow / sumW) : centerFlow.xy;
	float filteredConf = (sumW > 1e-5) ? (sumConf / sumW) : centerFlow.z;

	// Forward-Backward optical flow consistency penalizes occluded vectors behind moving mobs & contraptions
	if (uHasBackFlow != 0) {
		vec2 prevUv = vTexCoord + filteredFlow;
		if (prevUv.x >= 0.0 && prevUv.x <= 1.0 && prevUv.y >= 0.0 && prevUv.y <= 1.0) {
			vec2 backFlowP2C = texture(uBackFlowTex, prevUv).xy;
			float cycleErr = length(filteredFlow + backFlowP2C);
			float tol = max(0.0045, length(filteredFlow) * 0.34);
			float fbConsistency = clamp(1.25 - (cycleErr / tol) * 0.85, 0.0, 1.0);
			filteredConf *= mix(0.32, 1.0, fbConsistency);
		}
	}

	fragColor = vec4(filteredFlow, filteredConf, min(centerFlow.w, 1.0));
}
