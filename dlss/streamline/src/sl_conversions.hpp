/* SPDX-License-Identifier: Apache-2.0 */
#pragma once
#include "caelum_dlss_sl.h"
#include <cstring>
#include <sl.h>
#include <sl_dlss.h>
#include <sl_dlss_g.h>

namespace csl {
inline sl::Boolean flag(uint32_t value) { return value ? sl::eTrue : sl::eFalse; }

inline sl::DLSSGOptions generation(const CslDlssGOptions& o) {
    sl::DLSSGOptions p{};
    p.mode = static_cast<sl::DLSSGMode>(o.mode);
    p.numFramesToGenerate = o.numFramesToGenerate;
    p.flags = static_cast<sl::DLSSGFlags>(o.flags);
    p.dynamicResWidth = o.dynamicResWidth;
    p.dynamicResHeight = o.dynamicResHeight;
    p.numBackBuffers = o.numBackBuffers;
    p.mvecDepthWidth = o.mvecDepthWidth;
    p.mvecDepthHeight = o.mvecDepthHeight;
    p.colorWidth = o.colorWidth;
    p.colorHeight = o.colorHeight;
    p.colorBufferFormat = o.colorBufferFormat;
    p.mvecBufferFormat = o.mvecBufferFormat;
    p.depthBufferFormat = o.depthBufferFormat;
    p.hudLessBufferFormat = o.hudLessBufferFormat;
    p.uiBufferFormat = o.uiBufferFormat;
    p.queueParallelismMode = static_cast<sl::DLSSGQueueParallelismMode>(o.queueParallelismMode);
    p.enableUserInterfaceRecomposition = flag(o.enableUserInterfaceRecomposition);
    p.dynamicTargetFrameRate = o.dynamicTargetFrameRate;
    return p;
}

inline sl::DLSSOptions resolution(const CslDlssOptions& o) {
    sl::DLSSOptions p{};
    p.mode = static_cast<sl::DLSSMode>(o.mode);
    p.outputWidth = o.outputWidth;
    p.outputHeight = o.outputHeight;
    p.preExposure = o.preExposure;
    p.exposureScale = o.exposureScale;
    p.colorBuffersHDR = flag(o.hdr);
    p.indicatorInvertAxisX = flag(o.invertX);
    p.indicatorInvertAxisY = flag(o.invertY);
    p.dlaaPreset = p.qualityPreset = p.balancedPreset = p.performancePreset =
        p.ultraPerformancePreset = p.ultraQualityPreset = static_cast<sl::DLSSPreset>(o.preset);
    p.useAutoExposure = flag(o.autoExposure);
    p.alphaUpscalingEnabled = flag(o.alphaUpscaling);
    return p;
}

inline sl::Constants constants(const CslConstants& c) {
    sl::Constants p{};
    std::memcpy(&p.cameraViewToClip, c.cameraViewToClip, sizeof c.cameraViewToClip);
    std::memcpy(&p.clipToCameraView, c.clipToCameraView, sizeof c.clipToCameraView);
    std::memcpy(&p.clipToLensClip, c.clipToLensClip, sizeof c.clipToLensClip);
    std::memcpy(&p.clipToPrevClip, c.clipToPrevClip, sizeof c.clipToPrevClip);
    std::memcpy(&p.prevClipToClip, c.prevClipToClip, sizeof c.prevClipToClip);
    p.jitterOffset = {c.jitterX, c.jitterY};
    p.mvecScale = {c.mvScaleX, c.mvScaleY};
    p.cameraPinholeOffset = {c.pinholeX, c.pinholeY};
    p.cameraPos = {c.cameraPos[0], c.cameraPos[1], c.cameraPos[2]};
    p.cameraUp = {c.cameraUp[0], c.cameraUp[1], c.cameraUp[2]};
    p.cameraRight = {c.cameraRight[0], c.cameraRight[1], c.cameraRight[2]};
    p.cameraFwd = {c.cameraFwd[0], c.cameraFwd[1], c.cameraFwd[2]};
    p.cameraNear = c.cameraNear;
    p.cameraFar = c.cameraFar;
    p.cameraFOV = c.cameraFov;
    p.cameraAspectRatio = c.cameraAspectRatio;
    p.motionVectorsInvalidValue = c.motionVectorsInvalidValue;
    p.minRelativeLinearDepthObjectSeparation = c.minRelativeLinearDepthObjectSeparation;
    p.depthInverted = flag(c.depthInverted);
    p.cameraMotionIncluded = flag(c.cameraMotionIncluded);
    p.motionVectors3D = flag(c.motionVectors3D);
    p.reset = flag(c.reset);
    p.orthographicProjection = flag(c.orthographicProjection);
    p.motionVectorsDilated = flag(c.motionVectorsDilated);
    p.motionVectorsJittered = flag(c.motionVectorsJittered);
    return p;
}

inline sl::ResourceTag tag(const CslTag& t, sl::Resource& r) {
    r.native = t.resource;
    r.view = t.view;
    r.memory = t.memory;
    r.state = t.state;
    r.width = t.width;
    r.height = t.height;
    r.nativeFormat = t.nativeFormat;
    r.mipLevels = t.mipLevels;
    r.arrayLayers = t.arrayLayers;
    r.flags = t.flags;
    r.usage = t.usage;
    sl::Extent extent{t.top, t.left, t.extentWidth, t.extentHeight};
    return {t.resource ? &r : nullptr, t.type, static_cast<sl::ResourceLifecycle>(t.lifecycle), &extent};
}
} // namespace csl
