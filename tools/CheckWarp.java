import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;
import java.nio.file.*;

// Run from project root with LWJGL core, OpenGL, GLFW and platform natives on classpath.
class CheckWarp {
    static int program;
    static void shader(int type, String source) {
        int s = glCreateShader(type);
        glShaderSource(s, source);
        glCompileShader(s);
        if (glGetShaderi(s, GL_COMPILE_STATUS)==0) throw new AssertionError(glGetShaderInfoLog(s));
        glAttachShader(program,s);
    }
    static void tex(int i, String name, float[] data) {
        glActiveTexture(GL_TEXTURE0+i);
        glBindTexture(GL_TEXTURE_2D, glGenTextures());
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA32F,16,1,0,GL_RGBA,GL_FLOAT,data);
        glUniform1i(glGetUniformLocation(program,name),i);
    }
    public static void main(String[] args) throws Exception {
        if (!glfwInit()) throw new AssertionError();
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        long window=glfwCreateWindow(16,16,"Warp test",0,0);
        glfwMakeContextCurrent(window);
        org.lwjgl.opengl.GL.createCapabilities();
        System.out.println(glGetString(GL_RENDERER));
        program=glCreateProgram();
        shader(GL_VERTEX_SHADER,"#version 330 core\nout vec2 vTexCoord; void main(){vTexCoord=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(vTexCoord*2.-1.,0.,1.);}");
        shader(GL_FRAGMENT_SHADER,Files.readString(Path.of(args.length>0 ? args[0] : "core/src/client/resources/assets/pixelscale/shaders/flow_interpolate.frag")));
        glLinkProgram(program);
        if(glGetProgrami(program,GL_LINK_STATUS)==0) throw new AssertionError(glGetProgramInfoLog(program));
        glUseProgram(program);
        glBindVertexArray(glGenVertexArrays());
        glViewport(0,0,16,1);

        glUniform1i(glGetUniformLocation(program,"uSkipSubTexelSharpen"),1);
        int failures=0, checks=0;
        for (int factor=2; factor<=4; factor++) for (int step=1; step<factor; step++) {
            glUniform1f(glGetUniformLocation(program,"uAlpha"),(float)step/factor);
            for(int side:new int[]{0,15}) for(int sky:new int[]{0,2}) for(int mask:new int[]{0,1}) {
                // One pixel per display step. Only one source is on screen, landing on a red hand.
                float[] flow=new float[64], hand=new float[64], blank=new float[64];
                hand[(side==0 ? step : 15-(factor-step))*4]=1;
                checks++;
                for(int i=0;i<64;i+=4){ blank[i+1]=1; flow[i]=factor/16f; flow[i+2]=1; flow[i+3]=sky; }
                tex(0,"uFlowTex",flow);
                tex(1,"uPrevTex",side==0?hand:blank);
                tex(2,"uCurrTex",side==15?hand:blank);
                tex(3,"uHandMaskPrevTex",side==0?hand:blank);
                tex(4,"uHandMaskCurrTex",side==15?hand:blank);
                glUniform1i(glGetUniformLocation(program,"uHasHandMask"),mask);
                glDrawArrays(GL_TRIANGLES,0,3);
                float[] pixel=new float[4];
                glReadPixels(side,0,1,1,GL_RGBA,GL_FLOAT,pixel);
                if(glGetError()!=GL_NO_ERROR || Math.abs(pixel[0]-(1-mask))>.01) {
                    failures++;
                    System.out.println("FAIL "+step+"/"+factor+" x="+side+" sky="+sky+" mask="+mask+" red="+pixel[0]);
                }
            }
        }
        glfwTerminate();
        if(failures!=0) throw new AssertionError(failures+" / "+checks+" failed");
        System.out.println(checks+"/"+checks+" passed");
    }
}

