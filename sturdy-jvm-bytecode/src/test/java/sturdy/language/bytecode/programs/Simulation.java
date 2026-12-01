package sturdy.language.bytecode.programs;

import java.util.*;

// a bank account simulation using interfaces with static and private methods, varargs, switch expressions,
// custom iterables, nested classes accessing private members of the outer class, and text blocks
public class Simulation {
    interface Account extends Comparable<Account> {
        String id();
        long balance();
        void apply(Transaction t) throws InsufficientFundsException;

        static String format(long cents) { return sign(cents) + Math.abs(cents) / 100 + "." + pad(Math.abs(cents) % 100); }
        private static String sign(long cents) { return cents < 0 ? "-" : ""; }
        private static String pad(long v) { return v < 10 ? "0" + v : String.valueOf(v); }

        default int compareTo(Account other) { return Long.compare(balance(), other.balance()); }
    }

    enum Kind { DEPOSIT, WITHDRAW, FEE }

    record Transaction(Kind kind, long amount) {}

    static class InsufficientFundsException extends Exception {
        InsufficientFundsException(String id, long missing) { super(id + " is missing " + Account.format(missing)); }
    }

    private int processed = 0;

    class BasicAccount implements Account {
        private final String id;
        private long balance;
        BasicAccount(String id, long initial) { this.id = id; this.balance = initial; }
        public String id() { return id; }
        public long balance() { return balance; }
        public void apply(Transaction t) throws InsufficientFundsException {
            long delta = switch (t.kind()) {
                case DEPOSIT -> t.amount();
                case WITHDRAW, FEE -> -t.amount();
            };
            if (balance + delta < limit()) throw new InsufficientFundsException(id, limit() - (balance + delta));
            balance += delta;
            processed++;
        }
        long limit() { return 0; }
        @Override public String toString() { return id + ":" + Account.format(balance); }
    }

    class CreditAccount extends BasicAccount {
        CreditAccount(String id, long initial) { super(id, initial); }
        @Override long limit() { return -50000; }
        @Override public String toString() { return "credit " + super.toString(); }
    }

    static class Ledger implements Iterable<Transaction> {
        private final List<Transaction> entries = new ArrayList<>();
        void add(Transaction... ts) { entries.addAll(Arrays.asList(ts)); }
        public Iterator<Transaction> iterator() {
            return new Iterator<>() {
                int i = 0;
                public boolean hasNext() { return i < entries.size(); }
                public Transaction next() { return entries.get(i++); }
            };
        }
    }

    static int sum(int... xs) { int s = 0; for (int x : xs) s += x; return s; }

    static String describe(Object o) {
        return switch (o.getClass().getSimpleName()) {
            case "BasicAccount" -> "basic";
            case "CreditAccount" -> "credit";
            default -> "other";
        };
    }

    public static void main(String[] args) {
        Simulation sim = new Simulation();
        List<Account> accounts = new ArrayList<>();
        accounts.add(sim.new BasicAccount("A", 10000));
        accounts.add(sim.new CreditAccount("B", 500));
        accounts.add(sim.new BasicAccount("C", 0));
        Ledger ledger = new Ledger();
        ledger.add(new Transaction(Kind.DEPOSIT, 2550), new Transaction(Kind.WITHDRAW, 12000), new Transaction(Kind.FEE, 99));
        for (Account a : accounts) {
            for (Transaction t : ledger) {
                try {
                    a.apply(t);
                } catch (InsufficientFundsException e) {
                    System.out.println("rejected " + t.kind() + ": " + e.getMessage());
                }
            }
        }
        java.util.Collections.sort(accounts);
        System.out.println(accounts);
        System.out.println("processed " + sim.processed);
        System.out.println(sum() + " " + sum(1) + " " + sum(1, 2, 3));
        for (Account a : accounts) System.out.print(describe(a) + " ");
        System.out.println();
        String report = """
            Report:
              accounts: %d
            """.replace("%d", String.valueOf(accounts.size()));
        System.out.print(report);
        Object o = accounts.get(0);
        if (o instanceof BasicAccount b && b.balance() >= 0) System.out.println("non-negative " + b.id());
        StringBuilder sb = new StringBuilder("abcdef");
        sb.insert(3, "-").deleteCharAt(0).replace(0, 1, "BB").append(true).append(3.5f);
        System.out.println(sb + " " + sb.indexOf("-") + " " + sb.charAt(2));
        char c = 'a';
        c += 2;
        System.out.println(c + " " + (char) (c + 1) + " " + (c + 1));
    }
}
