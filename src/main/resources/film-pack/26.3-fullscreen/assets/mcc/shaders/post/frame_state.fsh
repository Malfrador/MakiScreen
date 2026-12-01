#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D CurrentSampler;
uniform sampler2D StateSampler;
uniform sampler2D PreviousSampler;

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

ivec3 framePixel(ivec2 topLeftPixel) {
    ivec2 mainSize = textureSize(CurrentSampler, 0);
    ivec2 frameSize = textureSize(PreviousSampler, 0);
    vec2 uv = vec2((float(topLeftPixel.x) + 0.5) / float(frameSize.x),
        1.0 - (float(topLeftPixel.y) + 0.5) / float(frameSize.y));
    ivec2 position = clamp(ivec2(uv * vec2(mainSize)), ivec2(0), mainSize - 1);
    return ivec3(round(texelFetch(CurrentSampler, position, 0).rgb * 255.0));
}

int sequence(ivec3 bytes) {
    return bytes.r | (bytes.g << 7) | (bytes.b << 14);
}

void main() {
    ivec3 marker = framePixel(ivec2(104, 4));
    vec4 prior = texelFetch(StateSampler, ivec2(0), 0);
    if (marker.r != 255 || marker.g != 0 || (marker.b != 1 && marker.b != 2)) {
        fragColor = vec4(0.0);
        return;
    }
    ivec3 incomingBytes = framePixel(ivec2(8, 4));
    int incoming = sequence(incomingBytes);
    ivec3 committedBytes = ivec3(round(prior.rgb * 255.0));
    int committed = sequence(committedBytes);
    // A skipped predecessor must not latch the old sequence until the next
    // keyframe. The decoder uses the most recently displayed reference.
    fragColor = incoming != committed
        ? vec4(vec3(incomingBytes) / 255.0, 1.0) : prior;
}
