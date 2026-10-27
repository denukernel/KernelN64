package kerneln64.export;

/** Kept in a final field so the savestate serializer never includes export metadata. */
public final class ExportVertex {
    private final float[] clip = new float[4];
    private final float[][] projection = new float[4][4];
    private boolean valid;
    public void remember(float[] position, float[][] matrix) {
        System.arraycopy(position, 0, clip, 0, 4);
        for (int i = 0; i < 4; i++) System.arraycopy(matrix[i], 0, projection[i], 0, 4);
        valid = true;
    }
    public void invalidate() { valid = false; }
    public float[] position() {
        if (!valid) return null;
        // Solve transpose(projection) * eye = clip. Preserve homogeneous coordinates.
        double[][] a = new double[4][5];
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 4; c++) a[r][c] = projection[c][r];
            a[r][4] = clip[r];
        }
        for (int col = 0; col < 4; col++) {
            int pivot = col;
            for (int r = col + 1; r < 4; r++) if (Math.abs(a[r][col]) > Math.abs(a[pivot][col])) pivot = r;
            if (Math.abs(a[pivot][col]) < 1e-12) return null;
            double[] row = a[col]; a[col] = a[pivot]; a[pivot] = row;
            double divisor = a[col][col];
            for (int c = col; c < 5; c++) a[col][c] /= divisor;
            for (int r = 0; r < 4; r++) if (r != col) {
                double factor = a[r][col];
                for (int c = col; c < 5; c++) a[r][c] -= factor * a[col][c];
            }
        }
        double w = a[3][4];
        if (Math.abs(w) < 1e-12) return null;
        float[] result = {(float)(a[0][4] / w), (float)(a[1][4] / w), (float)(a[2][4] / w)};
        for (float f : result) if (!Float.isFinite(f)) return null;
        return result;
    }
}
