package cardsapp

import cardsapp.records.ClassifyRequest
import cardsapp.records.ClassifyResponse

/**
 * ModelCard artefact answering predict(ClassifyRequest) -> ClassifyResponse over model-requests (GL-D-04).
 */
class ClassifierModelCard {

    static transactional = false
    static version = '1'
    static card = [kind: 'model', name: 'sku-classifier', task: 'classify', space: 'model-requests']

    ClassifyResponse predict(ClassifyRequest req) {
        String desc = req.description()?.toLowerCase(Locale.ROOT) ?: ''
        String category = desc.contains('heavy') ? 'freight' : 'parcel'
        new ClassifyResponse(req.requestId(), category)
    }
}
