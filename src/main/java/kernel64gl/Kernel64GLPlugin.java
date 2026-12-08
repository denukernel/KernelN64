package kernel64gl;

import kernel64gl.engine.HlePlugin;
import kernel64gl.engine.core.Rsp;
import kernel64gl.engine.opengl.FrameInterpolation;
import kernel64gl.engine.opengl.OpenGlGdp;
import kernel64gl.engine.rdp.Gdp;

import javax.media.opengl.GL;
import javax.swing.*;
import kerneln64.Main;
import kerneln64.scripting.LuaScripts;

/** Independent Java OpenGL renderer with its own decoder, cache and draw state. */
public final class Kernel64GLPlugin extends HlePlugin {
    private Kernel64GLSettings.Options options=Kernel64GLSettings.defaults();
    private int swapInterval=-1;
    private final FrameInterpolation interpolation = new FrameInterpolation();
    private final java.util.concurrent.atomic.AtomicReference<Kernel64GLSettings.Options> pending=new java.util.concurrent.atomic.AtomicReference<>();

    /** Publish from the settings dialog; GL resources change only with their context current. */
    public void applyLive(Kernel64GLSettings.Options next) {
        pending.set(next);
        SwingUtilities.invokeLater(()->{
            if(Main.video==null || Main.video.gfxPlugin!=this || kernel64gl.engine.opengl.OpenGlGdp.hDC==null)return;
            var window=HlePlugin.hWnd;
            var drawable=kernel64gl.engine.opengl.OpenGlGdp.hDC;
            if(window!=null && drawable instanceof java.awt.Component canvas){
                boolean resize=canvas.getWidth()!=next.width() || canvas.getHeight()!=next.height();
                window.setResizable(!next.lockWindow());window.setAlwaysOnTop(next.alwaysOnTop());
                if(resize){canvas.setPreferredSize(new java.awt.Dimension(next.width(),next.height()));window.pack();}
            }
        });
    }

    @Override protected void loadSettings() {options=Kernel64GLSettings.load();options.applyRenderer();}
    @Override public void romOpen() {
        romOpen(false);
    }
    @Override public void romOpen(boolean preserveWindowSize) {
        interpolation.reset();
        pending.set(null);loadSettings();swapInterval=-1;super.romOpen(preserveWindowSize);
        System.out.println("graphics: Kernel64GL (independent java renderer, GLSL RDP combiner)");
    }
    @Override public void romClosed() {
        interpolation.reset();
        super.romClosed();
    }
    public void resetInterpolation() {
        interpolation.reset();
    }
    @Override public void updateScreen() {
        boolean enabled = Main.FrameLimit && Main.SpeedMultiplier == 1
            && LuaScripts.frameInterpolationEnabled();
        boolean drawn = (Rsp.gdp.changed & Gdp.CHANGED_COLORBUFFER) != 0;
        if (interpolation.present(OpenGlGdp.hDC, enabled, drawn, Main.video.currentFrame)) {
            Rsp.gdp.changed &= ~Gdp.CHANGED_COLORBUFFER;
        } else {
            super.updateScreen();
        }
        if (drawn) OpenGlGdp.beginFrame();
    }
    public static int requestedSwapInterval(boolean vsync,boolean limited,float speed) {
        return vsync && limited && speed<=1?1:0;
    }
    @Override public void configureContext(GL gl,boolean created) {
        if(!created){
            var next=pending.getAndSet(null);
            if(next!=null){
                var gdp=kernel64gl.engine.opengl.OpenGlGdp.cache;
                // Finish any old batch before changing its host drawing policy.
                kernel64gl.engine.opengl.OpenGlGdp.OGL_DrawTriangles();
                boolean rebuild=next.advanced().textureDepth()!=options.advanced().textureDepth()
                    || next.advanced().cacheMiB()!=options.advanced().cacheMiB();
                if(next.brightnessMode()!=options.brightnessMode())interpolation.reset();
                options=next;next.applyRenderer();
                gdp.config(next.advanced().cacheMiB()*1048576,next.advanced().textureDepth());
                if(rebuild)gdp.invalidateHostTextures();
                // Recompute culling, texture use, filtering and the combiner without resetting guest state.
                kernel64gl.engine.core.Rsp.gsp.changed=-1;
                kernel64gl.engine.core.Rsp.gdp.changed=-1;gdp.changed=-1;
            }
        }
        int interval=requestedSwapInterval(options.vsync(),Main.FrameLimit,Main.SpeedMultiplier);
        if(created || interval!=swapInterval){gl.setSwapInterval(interval);swapInterval=interval;}
    }
    @Override public void pluginConfig(JFrame parent) {new Kernel64GLConfig(parent).setVisible(true);}
    @Override public void pluginAbout(JFrame parent) {
        JOptionPane.showMessageDialog(parent,"Kernel64GL\nJava OpenGL graphics with independent settings.\nIndependent decoder, texture cache and GLSL renderer.\nVSync is bypassed during fast mode.\nExperimental; compatibility is scene dependent.","Kernel64GL",JOptionPane.INFORMATION_MESSAGE);
    }
    @Override public void getPluginInfo(PluginInfo info) {
        info.name="Kernel64GL";info.version=0x0103;info.type=PLUGIN_TYPE_GFX;
        info.normalMemory=true;info.memoryBswaped=false;
    }
}
