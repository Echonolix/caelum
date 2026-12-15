package net.echonolix.caelum.upscaling.providers

import net.echonolix.caelum.dlss.*
import net.echonolix.caelum.upscaling.scene.Camera
import net.echonolix.caelum.fsr.FsrReactiveMask
import net.echonolix.caelum.fsr.FsrResource
import net.echonolix.caelum.upscaling.Lifetime
import net.echonolix.caelum.upscaling.scene.Frame
import net.echonolix.caelum.upscaling.scene.Size
import net.echonolix.caelum.upscaling.vulkan.*
import net.echonolix.caelum.vulkan.enums.VkImageLayout
import net.echonolix.caelum.xess.XessVulkanImage

internal fun intelVulkan(vk: VulkanDevice): VulkanProvider {
    val runtime = checkNotNull(vk.intel)
    return VulkanProvider { life, config ->
        val context = life.own(runtime.createVulkanContext(vk.device))
        object : VulkanEffect {
            override val input = context.prepare(config, vk.evidence)
            override val label = "XeSS ${runtime.version()}"
            private fun VulkanImage.xess() = XessVulkanImage(image, view, format, size.width, size.height, aspect.value)
            override fun bind(textures: VulkanImages): VulkanDispatch {
                val color = textures.color.xess()
                val motion = textures.motion.xess()
                val depth = textures.depth.xess()
                val output = textures.output.xess()
                return VulkanDispatch { _, command, frame ->
                    context.execute(command, color, motion, depth, output, input.width, input.height,
                        frame.jitter.x, frame.jitter.y, frame.reset).toString()
                }
            }
        }
    }
}

internal fun amdVulkan(life: Lifetime, vk: VulkanDevice): VulkanProvider {
    val backend = loadAmd(life, vk.evidence).vulkan(vk.device, vk.gdpa)
    return VulkanProvider { scope, config ->
        val upscaler = Upscale(scope, backend, config, vk.evidence)
        val context = upscaler.context
        object : VulkanEffect {
            override val input = upscaler.input
            override val label = "FSR ${context.providerVersion.name}"
            override fun sample(frame: Int, output: Size) = upscaler.sample(frame)
            private fun VulkanImage.fsr(state: UInt = 4u): FsrResource = context.image(image, format, size.extent(), usage, state)
            override fun bind(textures: VulkanImages): VulkanDispatch {
                val color = textures.color.fsr()
                val motion = textures.motion.fsr()
                val depth = textures.depth.fsr()
                val output = textures.output.fsr(2u)
                val exposure = textures.exposure.fsr()
                val mask = textures.maskStorage
                val generate = mask?.let {
                    FsrReactiveMask(checkNotNull(textures.opaque).fsr(), color, it.fsr(2u), input.extent(), 1f, 0.1f, 0.9f, 8u)
                }
                val reactive = textures.mask?.fsr()
                return VulkanDispatch { arena, command, frame ->
                    if (mask != null && generate != null) {
                        mask.transition(arena, command, VkImageLayout.GENERAL)
                        context.generateReactiveMask(command, generate)
                        textures.convertMask(arena, command)
                    }
                    context.dispatch(command, upscaler.parameters(frame, color, depth, motion, output, exposure, reactive))
                    "0"
                }
            }
        }
    }
}

internal fun nvidiaVulkan(life: Lifetime, vk: VulkanDevice, commands: Commands): VulkanProvider {
    val ngx = checkNotNull(vk.nvidia)
    val session = life.own(ngx.runtime.createVulkanSession(ngx.project, vk.device, vk.gipa, vk.gdpa))
    ngx.checkInit(session)
    return VulkanProvider { scope, config ->
        val settings = ngx.settings(session, config)
        commands.begin(scope.arena)
        val feature = if (ngx.reconstruct) scope.own(session.createRayReconstructionFeature(
            commands.command, settings, ngx.rrOptions,
        )) else scope.own(session.createFeature(commands.command, settings))
        commands.submit(scope.arena)
        vk.evidence.meta("create-${config.output}-${config.quality}", feature.createResult)
        object : VulkanEffect {
            override val input = Size(settings.renderWidth, settings.renderHeight)
            override val label = ngx.label
            private fun VulkanImage.ngx() = DlssVulkanImage(image, view, format, size.width, size.height, aspect.value)
            override fun bind(textures: VulkanImages): VulkanDispatch {
                val color = textures.color.ngx()
                val motion = textures.motion.ngx()
                val depth = textures.depth.ngx()
                val output = textures.output.ngx()
                val exposure = textures.exposure.ngx()
                if (feature is DlssdVulkanFeature) {
                    val rays = checkNotNull(textures.rays).map { it.ngx() }
                    return VulkanDispatch { _, command, frame ->
                        val camera = Camera(frame)
                        feature.evaluate(
                            command, color, depth, motion, output, rays.diffuse, rays.specular, rays.normals, null,
                            camera.view, camera.projection, frame.jitter.x, frame.jitter.y, frame.reset,
                            specularHitDistance = rays.distance, exposure = exposure, options = dlssFrame,
                        ).toString()
                    }
                }
                check(feature is DlssVulkanFeature)
                return VulkanDispatch { _, command, frame ->
                    feature.evaluate(command, color, depth, motion, output, frame.jitter.x, frame.jitter.y, frame.reset,
                        exposure = exposure, options = dlssFrame).toString()
                }
            }
        }
    }
}
