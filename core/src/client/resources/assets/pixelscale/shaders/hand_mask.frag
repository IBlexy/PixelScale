#version 330 core

// PixelScale First-Person Hand & Held-Item Depth Mask
// Extracts a pixel-accurate foreground mask from pre-hand vs post-hand depth buffers
// so Frame Generation (2x/3x/4x) and TSR never warp or ghost swinging tools/weapons.

uniform sampler2D uPreDepthTex;
uniform sampler2D uPostDepthTex;
uniform vec2 uTexelSize;
uniform int uIsReverseZ;
uniform int uDepthCleared;

in vec2 vTexCoord;
out vec4 fragColor;

bool isFarPlane(float depth) {
	return (uIsReverseZ != 0) ? (depth <= 0.00015) : (depth >= 0.99985);
}

bool isHandSample(vec2 uv) {
	vec2 cUv = clamp(uv, 0.0, 1.0);
	float postD = texture(uPostDepthTex, cUv).r;
	if (uDepthCleared != 0) {
		return !isFarPlane(postD);
	}
	// Iris depthtex2 (pre-hand) vs depthtex1 (post-hand): comparing direct depth delta is
	// invariant to Reverse-Z vs Forward-Z so ultra-close Reverse-Z hand pixels (~0.9999) are never dropped.
	float preD = texture(uPreDepthTex, cUv).r;
	return abs(postD - preD) > 0.00005;
}

#if __VERSION__ >= 450
// Each gather covers three points of the diamond and one unused corner.
// Nearest clamp-to-edge samplers, same dimensions as the mask.
bvec4 gatherHand(vec2 offset) {
	vec2 uv = vTexCoord + offset * uTexelSize;
	vec4 post = textureGather(uPostDepthTex, uv);
	if (uDepthCleared != 0) {
		return uIsReverseZ != 0 ? greaterThan(post, vec4(0.00015)) : lessThan(post, vec4(0.99985));
	}
	return greaterThan(abs(post - textureGather(uPreDepthTex, uv)), vec4(0.00005));
}
#endif

void main() {
	// R = 2-texel dilated exclusion zone (FG / TSR / motion-blur tap rejection)
	// G = exact un-dilated hand pixel core (motion-blur center check without bloated sharp halo)
	if (isHandSample(vTexCoord)) {
		fragColor = vec4(1.0, 1.0, 0.0, 1.0);
		return;
	}

	// 2-texel dilation prevents silhouette tearing on fast sword/arm swings and TAA-jittered shader edges
#if __VERSION__ >= 450
	bvec4 left = gatherHand(vec2(-1.5, -0.5));
	bvec4 top = gatherHand(vec2(0.5, -1.5));
	bvec4 right = gatherHand(vec2(1.5, 0.5));
	bvec4 bottom = gatherHand(vec2(-0.5, 1.5));
	bool edge1 = left.y || top.x || right.w || bottom.z;
	bool edge2 = any(left.xz) || any(top.yw) || any(right.xz) || any(bottom.yw);
#else
	bool edge1 = isHandSample(vTexCoord + vec2( uTexelSize.x, 0.0))
		|| isHandSample(vTexCoord + vec2(-uTexelSize.x, 0.0))
		|| isHandSample(vTexCoord + vec2(0.0,  uTexelSize.y))
		|| isHandSample(vTexCoord + vec2(0.0, -uTexelSize.y));
	if (edge1) {
		fragColor = vec4(0.85, 0.0, 0.0, 1.0);
		return;
	}

	vec2 t2 = uTexelSize * 2.0;
	bool edge2 = isHandSample(vTexCoord + vec2( t2.x, 0.0))
		|| isHandSample(vTexCoord + vec2(-t2.x, 0.0))
		|| isHandSample(vTexCoord + vec2(0.0,  t2.y))
		|| isHandSample(vTexCoord + vec2(0.0, -t2.y))
		|| isHandSample(vTexCoord + vec2( uTexelSize.x,  uTexelSize.y))
		|| isHandSample(vTexCoord + vec2(-uTexelSize.x,  uTexelSize.y))
		|| isHandSample(vTexCoord + vec2( uTexelSize.x, -uTexelSize.y))
		|| isHandSample(vTexCoord + vec2(-uTexelSize.x, -uTexelSize.y));

#endif
	fragColor = vec4(edge1 ? 0.85 : edge2 ? 0.55 : 0.0, 0.0, 0.0, 1.0);
}
