import orders.sat.records.Order

int count = args ? Integer.parseInt(args[0]) : 10
String prefix = args.size() > 1 ? args[1] : 'ord'
for (int i = 1; i <= count; i++) {
    space('orders') << new Order("${prefix}-${i}", "cust-${i}", 1000L * i, System.currentTimeMillis())
}
count
