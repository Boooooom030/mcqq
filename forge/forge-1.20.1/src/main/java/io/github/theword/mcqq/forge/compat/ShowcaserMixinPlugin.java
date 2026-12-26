package io.github.theword.mcqq.forge.compat;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

/**
 * 动态检测 Showcaser 模组是否存在；未安装 Showcaser 时自动跳过兼容 Mixin，保证零硬依赖。
 */
public final class ShowcaserMixinPlugin implements IMixinConfigPlugin {
    private static final String SHOWCASER_TARGET =
        "io/github/lolens/showcaser/network/message/s2c/ShareDisplayMessage.class";

    private boolean showcaserPresent;

    @Override
    public void onLoad(String mixinPackage) {
        this.showcaserPresent = isClassPresent(SHOWCASER_TARGET);
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName != null && mixinClassName.endsWith("MixinShareDisplayMessage")) {
            return this.showcaserPresent || isClassPresent(SHOWCASER_TARGET);
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    private static boolean isClassPresent(String resourcePath) {
        ClassLoader cl = ShowcaserMixinPlugin.class.getClassLoader();
        if (cl != null && cl.getResource(resourcePath) != null) {
            return true;
        }
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null && tccl.getResource(resourcePath) != null) {
            return true;
        }
        try (InputStream stream = MixinService.getService().getResourceAsStream(resourcePath)) {
            if (stream != null) {
                return true;
            }
        } catch (IOException | RuntimeException ignored) {
            // Fall through
        }
        return false;
    }
}
