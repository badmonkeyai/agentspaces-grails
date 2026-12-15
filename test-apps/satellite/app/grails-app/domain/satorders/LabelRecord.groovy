package satorders

class LabelRecord {
    String labelId
    String shipmentId
    String orderId
    String printerWorker
    long printedAtMs

    static constraints = {
        labelId blank: false
        shipmentId blank: false, unique: true
        orderId blank: false
        printerWorker blank: false
    }
}
