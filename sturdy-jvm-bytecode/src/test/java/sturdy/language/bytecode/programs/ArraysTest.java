package sturdy.language.bytecode.programs;

import java.util.Arrays;

public class ArraysTest {
    public static void main(String[] args) {
        int[] a = {5, 3, 9, 1, 7};
        int[] b = a.clone();
        Arrays.sort(b);
        System.out.println(Arrays.toString(a));
        System.out.println(Arrays.toString(b));
        System.out.println(Arrays.binarySearch(b, 7));
        int[][] grid = new int[3][4];
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 4; j++)
                grid[i][j] = i * j;
        System.out.println(Arrays.deepToString(grid));
        long[] longs = new long[3];
        Arrays.fill(longs, 4L);
        System.out.println(Arrays.toString(longs));
        int[] copy = Arrays.copyOf(a, 7);
        System.out.println(Arrays.toString(copy));
        String[] strs = {"pear", "apple", "fig"};
        String[] sorted = Arrays.copyOf(strs, strs.length);
        Arrays.sort(sorted);
        System.out.println(Arrays.toString(sorted));
        Object[] objs = strs;
        try {
            objs[0] = Integer.valueOf(1);
        } catch (ArrayStoreException e) {
            System.out.println("ase");
        }
        char[] cs = new char[4];
        System.arraycopy("abcdef".toCharArray(), 1, cs, 0, 4);
        System.out.println(new String(cs));
        System.out.println(Arrays.equals(new int[]{1, 2}, new int[]{1, 2}));
        System.out.println(a.getClass() == int[].class);
        System.out.println(strs.getClass().getName());
        double[] ds = {2.5, -1.0, 3.25};
        Arrays.sort(ds);
        System.out.println(Arrays.toString(ds));
    }
}
