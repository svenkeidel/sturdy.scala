package sturdy.language.bytecode.programs;

import java.util.*;
import java.util.concurrent.atomic.*;

public class RandomAndAtomics {
    public static void main(String[] args) {
        Random r = new Random(42);
        int[] counts = new int[6];
        for (int i = 0; i < 600; i++) counts[r.nextInt(6)]++;
        System.out.println(Arrays.toString(counts));
        System.out.println(r.nextLong() + " " + r.nextBoolean() + " " + r.nextDouble());
        AtomicInteger ai = new AtomicInteger();
        for (int i = 0; i < 10; i++) ai.incrementAndGet();
        System.out.println(ai.get() + " " + ai.getAndAdd(5) + " " + ai.compareAndSet(15, 1) + " " + ai);
        AtomicLong al = new AtomicLong(100);
        al.accumulateAndGet(7, Math::max);
        System.out.println(al.addAndGet(-50));
        AtomicReference<String> ref = new AtomicReference<>("a");
        ref.updateAndGet(s -> s + "b");
        System.out.println(ref.get());
        List<Integer> list = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7, 8));
        java.util.Collections.shuffle(list, new Random(7));
        System.out.println(list);
    }
}
