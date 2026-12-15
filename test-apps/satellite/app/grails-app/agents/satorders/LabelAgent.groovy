package satorders

import ai.badmonkey.agentspaces.agent.annotation.SpaceTake
import ai.badmonkey.agentspaces.spring.SpaceAgent
import orders.sat.records.Label

/**
 * Persists labels returned by child-JVM satellite processes idempotently (unique shipmentId, GL-Q-REL-01).
 */
@SpaceAgent(name = 'sat-label-saver', description = 'Saves printed labels to GORM')
class LabelAgent {

    @SpaceTake(space = 'labels', lease = '60s')
    void saveLabel(Label label) {
        LabelRecord existing = LabelRecord.findByShipmentId(label.shipmentId())
        if (existing != null) {
            return
        }
        new LabelRecord(
                labelId: label.labelId(),
                shipmentId: label.shipmentId(),
                orderId: label.orderId(),
                printerWorker: label.printerWorker(),
                printedAtMs: label.printedAtMs()
        ).save(failOnError: true, flush: true)
    }
}
