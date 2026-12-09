package com.yg.geoseek;

/**
 * 百度坐标工具：百度移动端 POI 返回的 100 倍百度墨卡托坐标(MC) <-> BD09 经纬度。
 *
 * 说明：
 * - 百度地图 WebAPI / 移动端搜索页返回的 x,y 是 BD09MC 米制坐标的 100 倍整数；
 *   转换系数表来自百度地图 JS API 的墨卡托投影算法（LLBAND/MCBAND + MC2LL）。
 * - BD09 经纬度 -> 100 倍 MC 用牛顿迭代反解，往返误差 < 1 个整数单位。
 * - 卫星瓦片索引计算：z 级瓦片边长(米) = 256 * 2^(18-z)；
 *   BD09MC 米制坐标 / 瓦片边长取整即 tx,ty（y 向北增大，与图像像素 y 相反）。
 */
public final class GeoUtil {
    private GeoUtil() {}

    /** 输入是 100 倍百度墨卡托坐标；输出 {lng, lat}（BD09 经纬度）。 */
    public static double[] mcToBd09(double x, double y) {
        // 还原成米制 BD09MC
        double mx = x / 100.0;
        double my = y / 100.0;
        int band = band(my);
        double[] c = MC2LL[band];

        double e = c[0] + c[1] * Math.abs(mx);
        double i = Math.abs(my) / c[9];
        double i2 = i * i;
        double i3 = i2 * i;
        double i4 = i2 * i2;
        double i5 = i4 * i;
        double i6 = i3 * i3;
        double aw = c[2] + c[3] * i + c[4] * i2 + c[5] * i3
                  + c[6] * i4 + c[7] * i5 + c[8] * i6;
        if (mx < 0) e = -e;
        if (my < 0) aw = -aw;
        return new double[] { e, aw };
    }

    /** 输入 BD09 经纬度；输出 {"x","y"}（100 倍百度墨卡托坐标，字符串形式）。 */
    public static String[] llToMc(double lng, double lat) {
        double[] mc = llToMcMeters(lng, lat);
        return new String[] {
            String.valueOf(Math.round(mc[0] * 100.0)),
            String.valueOf(Math.round(mc[1] * 100.0))
        };
    }

    /** BD09 经纬度 -> BD09MC 米制坐标（内部用；非 100 倍）。 */
    public static double[] llToMcMeters(double lng, double lat) {
        // 初值：标准 Web Mercator（米），纬度带用它定位已足够
        double rad = Math.toRadians(lat);
        double y = Math.log(Math.tan(Math.PI / 4.0 + rad / 2.0)) * 20037508.34 / Math.PI;

        double my = y;
        for (int k = 0; k < 24; k++) {
            int band = band(my);
            double[] c = MC2LL[band];
            double t = Math.abs(my) / c[9];

            // 牛顿迭代解多项式 p(t) = |lat|
            for (int j = 0; j < 24; j++) {
                double t2 = t * t, t3 = t2 * t, t4 = t2 * t2, t5 = t4 * t;
                double f = c[2] + c[3] * t + c[4] * t2 + c[5] * t3
                         + c[6] * t4 + c[7] * t5 + c[8] * (t3 * t3) - Math.abs(lat);
                double fp = c[3] + 2.0 * c[4] * t + 3.0 * c[5] * t2
                          + 4.0 * c[6] * t3 + 5.0 * c[7] * t4 + 6.0 * c[8] * t5;
                if (Math.abs(fp) < 1e-12) break;
                double d = f / fp;
                t -= d;
                if (Math.abs(d) < 1e-12) break;
            }
            double yn = t * c[9];
            if (lat < 0) yn = -yn;
            if (Math.abs(yn - my) < 1e-7) { my = yn; break; }
            my = yn;
        }

        int band = band(my);
        double[] c = MC2LL[band];
        double x = (Math.abs(lng) - c[0]) / c[1];
        if (lng < 0) x = -x;
        return new double[] { x, my };
    }

    /** BD09 经纬度 + zoom -> 卫星瓦片索引 {tx, ty}（y 是瓦片行号，向北增大）。 */
    public static int[] llToTile(double lng, double lat, int zoom) {
        double[] mc = llToMcMeters(lng, lat);
        double res = 256.0 * Math.pow(2.0, 18 - zoom); // 每像素米数 * 256 = 瓦片边长
        return new int[] {
            (int) Math.floor(mc[0] / res),
            (int) Math.floor(mc[1] / res)
        };
    }

    /** 生成无 AK 百度卫星瓦片 URL（z 建议 16~18）。 */
    public static String satelliteTileUrl(int tx, int ty, int zoom) {
        int s = (Math.abs(tx) + Math.abs(ty)) % 10;
        return "https://shangetu" + s + ".map.bdimg.com/it/u=x=" + tx + ";y=" + ty
             + ";z=" + zoom + ";v=009;type=sate&fm=46";
    }

    private static int band(double my) {
        for (int i = 0; i < MCBAND.length; i++) {
            if (my >= MCBAND[i]) return i;
        }
        return MCBAND.length - 1;
    }

    private static final double[] MCBAND = {
        12890594.86, 8362377.87, 5591021.0, 3481989.83, 1678043.12, 0.0
    };

    private static final double[][] MC2LL = {
        { 1.410526172116255e-8, 8.98305509648872e-6, -1.9939833816331,
          200.9824383106796, -187.2403703815547, 91.6087516669843,
          -23.38765649603339, 2.57121317296198, -0.03801003308653, 17337981.2 },
        { -7.435856389565537e-9, 8.983055097726239e-6, -0.78625201886289,
          96.32687599759846, -1.85204757529826, -59.36935905485877,
          47.40033549296737, -16.50741931063887, 2.28786674699375, 10260144.86 },
        { -3.030883460898826e-8, 8.98305509983578e-6, 0.30071316287616,
          59.74293618442277, 7.357984074871, -25.38371002664745,
          13.45380521110908, -3.29883767235584, 0.32710905363475, 6856817.37 },
        { -1.981981304930552e-8, 8.983055099779535e-6, 0.03278182852591,
          40.31678527705744, 0.65659298677277, -4.44255534477492,
          0.85341911805263, 0.12923347998204, -0.04625736007561, 4482777.06 },
        { 3.09191371068437e-9, 8.983055096812155e-6, 0.00006995724062,
          23.10934304144901, -0.00023663490511, -0.6321817810242,
          -0.00663494467273, 0.03430082397953, -0.00466043876332, 2555164.4 },
        { 2.890871144776878e-9, 8.983055095805407e-6, -3.068298e-8,
          7.47137025468032, -0.00000353937994, -0.02145144861037,
          -0.00001234426596, 0.00010322952773, -0.00000323890364, 826088.5 }
    };
}
