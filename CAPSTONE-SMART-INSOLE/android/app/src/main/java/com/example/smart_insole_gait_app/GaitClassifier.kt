package com.example.smart_insole_gait_app

interface GaitClassifier {
    val status: ModelStatus
    suspend fun classify(input: GaitModelInput): Prediction
}

class ModelNotInstalledClassifier : GaitClassifier {
    override val status = ModelStatus.NOT_INSTALLED
    override suspend fun classify(input: GaitModelInput) = Prediction()
}
