#version 330 core

in vec2 aPos;
out vec2 vTexCoord;

void main() {
	// Fullscreen triangle covering [-1, 1] NDC with UVs in [0, 1] (compatible with Desktop GL 3.3 & Mobile GLES 3.0)
	vTexCoord = aPos * 0.5 + 0.5;
	gl_Position = vec4(aPos, 0.0, 1.0);
}
