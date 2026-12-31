#version 330 core

// 2x2 Box / Bilinear Downsample for Optical Flow Image Pyramid
uniform sampler2D uInputTex;
uniform vec2 uTexelSize; // 1.0 / inputSize

in vec2 vTexCoord;
out vec4 fragColor;

void main() {
	vec2 o = uTexelSize * 0.5;
	vec3 c0 = texture(uInputTex, vTexCoord + vec2(-o.x, -o.y)).rgb;
	vec3 c1 = texture(uInputTex, vTexCoord + vec2( o.x, -o.y)).rgb;
	vec3 c2 = texture(uInputTex, vTexCoord + vec2(-o.x,  o.y)).rgb;
	vec3 c3 = texture(uInputTex, vTexCoord + vec2( o.x,  o.y)).rgb;
	vec3 avg = (c0 + c1 + c2 + c3) * 0.25;
	float luma = dot(avg, vec3(0.299, 0.587, 0.114));
	fragColor = vec4(avg, luma);
}
