package cardsapp

class UrlMappings {
    static mappings = {
        "/apps/stock-board/"(controller: 'stockBoard', action: 'index')
        "/apps/stock-board"(controller: 'stockBoard', action: 'index')
        "/$controller/$action?/$id?(.$format)?" {
            constraints {}
        }
        "/"(view: '/index')
        "500"(view: '/error')
        "404"(view: '/notFound')
    }
}
