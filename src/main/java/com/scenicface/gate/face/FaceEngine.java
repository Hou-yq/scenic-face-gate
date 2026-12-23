package com.scenicface.gate.face;

/**
 * 视觉引擎边界：输入一张图片的字节，输出检测/质量所需的原始度量与特征向量。
 * 质量阈值判断、决策逻辑、存储都不在 face 包内。
 */
public interface FaceEngine {

    /**
     * 分析图片：检测人脸、算光照/清晰度等原始度量，并为人脸生成特征向量。
     * 若图片无法解码，抛 FaceEngineException("IMAGE_UNREADABLE")。
     * 未检测到人脸不是异常：返回 faceCount=0 且人脸相关度量为 null。
     */
    FaceAnalysis analyze(byte[] imageBytes);

    /** 当前引擎的模型版本标识，例如 yunet-2023mar+sface-2021dec。 */
    String modelVersion();
}
