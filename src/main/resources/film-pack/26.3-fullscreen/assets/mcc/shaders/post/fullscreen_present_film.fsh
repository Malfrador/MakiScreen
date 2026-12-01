#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D InSampler;
uniform sampler2D StateSampler;
layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    vec2 frameSize = vec2(textureSize(InSampler, 0));
    vec2 windowSize = abs(vec2(1.0 / dFdx(texCoord.x), 1.0 / dFdy(texCoord.y)));
    float videoAspect = frameSize.x / frameSize.y;
    float windowAspect = windowSize.x / windowSize.y;
    vec2 extent = windowAspect > videoAspect
        ? vec2(videoAspect / windowAspect, 1.0)
        : vec2(1.0, windowAspect / videoAspect);
    vec2 uv = (texCoord - (vec2(1.0) - extent) * 0.5) / extent;
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    // The first tile carries frame IDs and a keyframe flag in three short
    // strips. Keep them in the decoder target, but extend the first picture
    // row over them only when presenting the completed video to the screen.
    vec2 source = uv * frameSize;
    // Extend the mask by half a texel to cover bilinear filtering at its edge.
    bool metadataStrip = source.y > frameSize.y - 8.5
        && (source.x < 16.5 || (source.x >= 47.5 && source.x < 64.5)
            || (source.x >= 95.5 && source.x < 112.5));
    if (metadataStrip && texelFetch(StateSampler, ivec2(0), 0).a > 0.5) {
        uv.y = 1.0 - 8.5 / frameSize.y;
    }
    fragColor = texture(InSampler, uv);
}
