package cardsapp

import grails.converters.JSON

/**
 * Controller advertising an AppCard of kind 'peer' at /apps/stock-board/ (GL-D-05).
 */
class StockBoardController {

    static appCard = [
            name       : 'stock-board',
            version    : '1',
            description: 'Live inventory stock board',
            reads      : ['inventory/data']
    ]

    def index() {
        render([board: 'stock-board', status: 'ok'] as JSON)
    }
}
