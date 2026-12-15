package cardsapp

class StockItem {
    String sku
    String warehouse
    int qty

    static constraints = {
        sku blank: false, unique: true
        warehouse blank: false
        qty min: 0
    }
}
