package com.hands.db

import android.graphics.*
import android.os.Build

/**
 * Unified shader background engine (Android AGSL RuntimeShader, API 33+;
 * canvas fallback below). Same fragment-source shape / uniforms as the web
 * WebGL engine and desktop GLSL entries, so shader entries can ship as
 * small text via hotupdate/market. Uniforms: time, resolution, accentColor,
 * audioLevels (kick/bass/vocal/melody), beatPulse, sectionState(mode).
 * Modes: 0 grid wall, 1 pixel diffusion, 2 sea ripple, 3 noise blur,
 * 4 fluid gradient, 5 starfield.
 * 批次C 新增 (学逻辑自研 AGSL, 署名见 SimilarFx.kt 文件头):
 * 6 glitch RGB-split bands + scanline tear (Glitchframe MIT 效果清单),
 * 7 ring spectrum + bass grow (ClipWeaver MIT visualizer),
 * 8 rain/fog weather atmosphere (Phrasync Apache-2.0),
 * 9 beat flash + zoom rings (Phrasync FX lanes; flash 封顶防强闪烁)。
 * 这四 mode 吃真实 u_levels (kick/bass/vocal/melody) 与 u_beat;
 * Canvas 等价版在 SimilarFx family 55/51/60/62 (导出软件画布不黑屏)。
 */
object ShaderBg {
    const val SRC = """
uniform float u_time;
uniform vec2 u_res;
uniform vec3 u_accent;
uniform vec4 u_levels;
uniform float u_beat;
uniform float u_mode;
float hash(vec2 p){return fract(sin(dot(p,vec2(127.1,311.7)))*43758.5453);}
float noise(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);
 return mix(mix(hash(i),hash(i+vec2(1,0)),f.x),mix(hash(i+vec2(0,1)),hash(i+vec2(1,1)),f.x),f.y);}
half4 main(vec2 fragCoord){
 vec2 uv=fragCoord/u_res;vec2 p=uv*2.-1.;p.x*=u_res.x/u_res.y;
 vec3 col=vec3(0.10,0.06,0.22);float t=u_time;
 if(u_mode<0.5){vec2 g=vec2(8.,4.);vec2 cell=floor(uv*g);
  float scan=step(abs(cell.y-mod(floor(t*1.4),4.)),0.1);
  float alt=mod(cell.x+cell.y,2.);
  col=mix(vec3(0.16,0.10,0.34),vec3(0.30,0.20,0.55),alt);
  col+=u_accent*scan*(0.35+0.4*u_beat);
  vec2 f=fract(uv*g);col*=smoothstep(0.,0.04,f.x)*smoothstep(1.,0.96,f.x);}
 else if(u_mode<1.5){col=vec3(0.96,0.93,0.90);vec2 g=uv*vec2(90.,50.);vec2 cell=floor(g);
  float h=hash(cell);float d=length(p-vec2(0.,0.15));
  if(h>d*0.85){vec2 f=abs(fract(g)-0.5);
   float x1=smoothstep(0.16,0.05,abs(f.x-f.y));
   col=mix(col,mix(u_accent,vec3(0.62,0.42,0.88),h),x1*0.85);}}
 else if(u_mode<2.5){col=mix(vec3(0.01,0.03,0.09),vec3(0.03,0.08,0.20),uv.y);
  float rip=sin(length(p-vec2(0.3,-0.2))*24.-t*(2.+3.*u_levels.x))*0.5+0.5;
  col+=u_accent*rip*0.12*(0.4+u_levels.y);
  float st=step(0.998,hash(floor(uv*vec2(320.,180.))));
  col+=vec3(st)*(0.5+0.5*sin(t*2.+hash(floor(uv*vec2(320.,180.)))*40.));}
 else if(u_mode<3.5){float n=noise(uv*6.+t*0.05);
  col=mix(vec3(0.12,0.07,0.28),u_accent*0.55,n);
  col+=(hash(uv*u_res+t)-0.5)*0.08;}
 else if(u_mode<4.5){float n=noise(uv*3.+vec2(t*0.08,t*0.05));
  float m=noise(uv*5.-t*0.06);
  col=mix(vec3(0.05,0.04,0.14),u_accent,n);
  col=mix(col,vec3(0.95,0.55,0.75),m*0.35);}
 else{col=vec3(0.01,0.02,0.06);vec2 g=floor(uv*vec2(360.,200.));float h=hash(g);
  float st=step(0.997,h);col+=vec3(st)*(0.4+0.6*abs(sin(t+h*50.)));
  col+=u_accent*0.10*noise(uv*4.+t*0.03);}
 col*=1.-0.175*dot(p,p);
 return half4(col,1.0);
}
"""

    /** 批次C AGSL (mode 6..9), 独立 shader 对象+独立失败标记:
     *  即使新 AGSL 在某机型编译失败, 也只回退 Canvas, 不毒化 mode 0..5。 */
    const val SRC_SIMILAR = """
uniform float u_time;
uniform vec2 u_res;
uniform vec3 u_accent;
uniform vec4 u_levels;
uniform float u_beat;
uniform float u_mode;
float hash(vec2 p){return fract(sin(dot(p,vec2(127.1,311.7)))*43758.5453);}
float noise(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);
 return mix(mix(hash(i),hash(i+vec2(1,0)),f.x),mix(hash(i+vec2(0,1)),hash(i+vec2(1,1)),f.x),f.y);}
half4 main(vec2 fragCoord){
 vec2 uv=fragCoord/u_res;vec2 p=uv*2.-1.;p.x*=u_res.x/u_res.y;
 vec3 col=vec3(0.05,0.04,0.14);float t=u_time;
 if(u_mode<0.5){col=vec3(0.05,0.04,0.14);}
 else if(u_mode<6.5){float frame=floor(t*9.);float band=floor(uv.y*18.);
  float burst=step(0.45,hash(vec2(frame,7.)));
  float shift=(hash(vec2(band,frame))-0.5)*0.16*burst*step(0.62,hash(vec2(frame,band)));
  vec2 guv=vec2(fract(uv.x+shift),uv.y);
  float rgb=0.006+0.02*u_beat;
  vec3 base=mix(vec3(0.05,0.04,0.14),u_accent,noise(guv*4.+t*0.15));
  col.r=mix(vec3(0.05,0.04,0.14),u_accent,noise((guv+vec2(rgb,0.))*4.+t*0.15)).r;
  col.g=base.g;
  col.b=mix(vec3(0.05,0.04,0.14),u_accent,noise((guv-vec2(rgb,0.))*4.+t*0.15)).b;
  float tear=smoothstep(0.004,0.0,abs(uv.y-fract(t*0.45)));
  col+=vec3(tear)*0.35*burst;
  col*=0.92+0.08*sin(fragCoord.y*1.7);}
 else if(u_mode<7.5){col=vec3(0.02,0.02,0.07);
  float ang=atan(p.y,p.x)+t*0.10;float rad=length(p);
  float seg=floor((ang/6.28318+0.5)*72.);
  float v=abs(sin(t*2.6+seg*0.62)*sin(t*1.1+seg*0.23))*(0.45+0.55*u_levels.y);
  float r0=0.42+0.07*u_levels.x;float r1=r0+0.10+0.42*v;
  float bar=step(r0,rad)*step(rad,r1);
  col+=u_accent*bar*(0.55+0.45*v);
  float peak=step(abs(rad-(r1+0.05+0.05*hash(vec2(seg,floor(t*2.))))),0.008);
  col+=vec3(peak)*0.8;
  col+=u_accent*0.35*exp(-rad*rad*3.0)*(0.4+0.6*u_beat);}
 else if(u_mode<8.5){col=mix(vec3(0.03,0.05,0.11),vec3(0.01,0.02,0.05),uv.y);
  vec2 rp=vec2(uv.x+uv.y*0.34,uv.y);
  vec2 cell=floor(rp*vec2(160.,60.));
  float fall=fract(hash(cell)*7.+t*(0.9+hash(cell.yx)));
  float drop=smoothstep(0.10,0.0,abs(fract(rp.x*160.)-0.5))*smoothstep(0.16,0.0,abs(fall-0.5));
  col+=vec3(0.65,0.76,0.90)*drop*0.55;
  float fog=noise(vec2(uv.x*3.-t*0.05,uv.y*6.))*smoothstep(0.45,0.95,uv.y);
  col=mix(col,vec3(0.55,0.62,0.75),fog*0.28);
  float flash=step(0.93,hash(vec2(floor(t*2.),3.)))*0.30*(1.-fract(t*2.));
  col+=vec3(0.78,0.84,1.0)*flash;}
 else{col=mix(vec3(0.03,0.03,0.09),u_accent*0.35,noise(uv*3.+t*0.06));
  float rad=length(p);
  float ring=smoothstep(0.03,0.0,abs(fract(rad*2.2-t*0.9)-0.5)-0.32);
  col+=u_accent*ring*(0.25+0.55*u_beat);
  col+=vec3(1.0)*0.28*u_beat*exp(-rad*rad*2.4);
  float sweep=smoothstep(0.16,0.0,abs(uv.x-fract(t*0.5)));
  col+=u_accent*sweep*0.22*u_beat;}
 col*=1.-0.175*dot(p,p);
 return half4(col,1.0);
}
"""
    private var shader: RuntimeShader? = null
    private var failed = false
    private var shaderSimilar: RuntimeShader? = null
    private var failedSimilar = false
    private val customCache = HashMap<Int, RuntimeShader?>()

    /** Precompile-check hot-delivered AGSL; null = invalid, caller falls
     *  back to a Canvas effect. Cached by source hash. */
    fun compileCustom(src: String): RuntimeShader? {
        if (Build.VERSION.SDK_INT < 33 || src.isBlank() || src.length > 20000) return null
        val key = src.hashCode()
        if (customCache.containsKey(key)) return customCache[key]
        val sh = try { RuntimeShader(src) } catch (e: Exception) { null }
        if (customCache.size > 24) customCache.clear()
        customCache[key] = sh
        return sh
    }

    /** Draw a hot shader effect. Same uniforms as SRC. Software canvas
     *  (export) returns false so caller paints the Canvas fallback. */
    fun drawCustom(cv: Canvas, w: Int, h: Int, src: String, time: Double,
                   accent: Int): Boolean {
        if (!cv.isHardwareAccelerated) return false
        val sh = compileCustom(src) ?: return false
        return try {
            sh.setFloatUniform("u_time", time.toFloat())
            sh.setFloatUniform("u_res", w.toFloat(), h.toFloat())
            sh.setFloatUniform("u_accent",
                Color.red(accent) / 255f, Color.green(accent) / 255f, Color.blue(accent) / 255f)
            sh.setFloatUniform("u_levels", 0.5f, 0.5f, 0.5f, 0.5f)
            sh.setFloatUniform("u_beat", 0.5f)
            sh.setFloatUniform("u_mode", 0f)
            val p = Paint(); p.shader = sh
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            true
        } catch (e: Exception) { false }
    }

    /** Returns true if shader painted the background.
     *  AGSL RuntimeShader only renders on a hardware-accelerated canvas.
     *  Export draws each frame into a software Bitmap canvas before GL
     *  upload, where RuntimeShader silently paints nothing/black while
     *  reporting success -- that made exported shader backgrounds black
     *  even though the (hardware) preview looked fine. Refuse software
     *  canvases so callers paint their Canvas equivalent instead, and do
     *  not poison [failed]: a later hardware preview must still work. */
    fun draw(cv: Canvas, w: Int, h: Int, mode: Int, time: Double,
             accent: Int, levels: FloatArray, beat: Double): Boolean {
        if (Build.VERSION.SDK_INT < 33 || (if (mode >= 6) failedSimilar else failed)) return false
        if (!cv.isHardwareAccelerated) return false
        return try {
            val sh = if (mode >= 6) shaderSimilar ?: RuntimeShader(SRC_SIMILAR).also { shaderSimilar = it }
                     else shader ?: RuntimeShader(SRC).also { shader = it }
            sh.setFloatUniform("u_time", time.toFloat())
            sh.setFloatUniform("u_res", w.toFloat(), h.toFloat())
            sh.setFloatUniform("u_accent",
                Color.red(accent) / 255f, Color.green(accent) / 255f, Color.blue(accent) / 255f)
            sh.setFloatUniform("u_levels",
                levels.getOrElse(0) { 0.5f }, levels.getOrElse(1) { 0.5f },
                levels.getOrElse(2) { 0.5f }, levels.getOrElse(3) { 0.5f })
            sh.setFloatUniform("u_beat", beat.toFloat())
            sh.setFloatUniform("u_mode", mode.toFloat())
            val p = Paint(); p.shader = sh
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            true
        } catch (e: Exception) { if (mode >= 6) failedSimilar = true else failed = true; false }
    }
}
