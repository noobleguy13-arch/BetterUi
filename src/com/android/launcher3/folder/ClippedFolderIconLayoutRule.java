package com.android.launcher3.folder;

import com.android.launcher3.Flags;

public class ClippedFolderIconLayoutRule {

    // BetterUi: One UI shows up to 9 apps in a 3x3 grid on a closed folder.
    public static final int MAX_NUM_ITEMS_IN_PREVIEW = 9;
    /** BetterUi: preview grid size. */
    public static final int PREVIEW_GRID_SIZE = 3;
    // BetterUi: measured on the APP_DRAWER capture (Google folder): each mini icon is ~21% of the
    // folder tile and centres are ~26.5% apart.
    private static final float ONEUI_ITEM_SIZE = 0.21f;
    private static final float ONEUI_ITEM_SPACING = 0.265f;
    private static final int MIN_NUM_ITEMS_IN_PREVIEW = 2;

    public static final float MIN_SCALE = 0.44f;
    public static final float MAX_SCALE = 0.51f;

    private static final float MAX_RADIUS_DILATION = 0.25f;
    // The max amount of overlap the preview items can go outside of the background bounds.
    public static final float ICON_OVERLAP_FACTOR = 1 + (MAX_RADIUS_DILATION / 2f);
    private static final float ITEM_RADIUS_SCALE_FACTOR = 1.15f;
    private static final float ITEM_RADIUS_SCALE_FACTOR_SHAPES = 1.2f;

    public static final int EXIT_INDEX = -2;
    public static final int ENTER_INDEX = -3;

    private float[] mTmpPoint = new float[2];

    private float mAvailableSpace;
    private float mRadius;
    private float mIconSize;
    private boolean mIsRtl;
    private float mBaselineIconScale;
    private int mNumFolderColumns;

    /**
     * initialize the layout rule
     */
    public void init(int availableSpace, float intrinsicIconSize, boolean rtl,
            int numFolderColumns) {
        mAvailableSpace = availableSpace;
        mRadius = (
                Flags.enableLauncherIconShapes()
                        ? ITEM_RADIUS_SCALE_FACTOR_SHAPES
                        : ITEM_RADIUS_SCALE_FACTOR) * availableSpace / 2f;
        mIconSize = intrinsicIconSize;
        mIsRtl = rtl;
        mBaselineIconScale = availableSpace / intrinsicIconSize;
        mNumFolderColumns = numFolderColumns;
    }

    /**
     * Computes positions for icons in Preview.
     *
     * @param index       index of icon in folder
     * @param curNumItems current number of preview items
     * @param params      params to update for icon
     */
    public PreviewItemDrawingParams computePreviewItemDrawingParams(int index, int curNumItems,
            PreviewItemDrawingParams params) {
        float totalScale = scaleForItem(curNumItems, 0);
        float transX;
        float transY;

        if (index == EXIT_INDEX) {
            // Exit position: just right of the first row
            getGridPosition(0, PREVIEW_GRID_SIZE, mTmpPoint);
        } else if (index == ENTER_INDEX) {
            // Enter position: just right of the last row
            getGridPosition(PREVIEW_GRID_SIZE - 1, PREVIEW_GRID_SIZE, mTmpPoint);
        } else if (index >= MAX_NUM_ITEMS_IN_PREVIEW) {
            // Items beyond those displayed in the preview are animated to the center
            mTmpPoint[0] = mTmpPoint[1] = mAvailableSpace / 2 - (mIconSize * totalScale) / 2;
        } else {
            getPosition(index, curNumItems, mTmpPoint);
        }

        transX = mTmpPoint[0];
        transY = mTmpPoint[1];

        if (params == null) {
            params = new PreviewItemDrawingParams(transX, transY, totalScale);
        } else {
            params.update(transX, transY, totalScale);
        }
        return params;
    }

    /**
     * Computes positions for icons in folder as part of spring animation. Here both preview icons
     * and the rest of the content icons are animated along the same grid.
     *
     * @param index          index of icon in folder
     * @param numItemsInPage current number of items in page
     * @param params         params to update for icon
     */
    public PreviewItemDrawingParams computeSpringAnimationItemParams(int index, int numItemsInPage,
            int page, PreviewItemDrawingParams params) {
        float totalScale = scaleForItem(numItemsInPage, page);
        float transX;
        float transY;

        if (numItemsInPage <= MAX_NUM_ITEMS_IN_PREVIEW) {
            getPosition(index, numItemsInPage, mTmpPoint);
        } else {
            getGridPosition(index / mNumFolderColumns, index % mNumFolderColumns, mTmpPoint);
        }

        transX = mTmpPoint[0];
        transY = mTmpPoint[1];

        if (params == null) {
            params = new PreviewItemDrawingParams(transX, transY, totalScale);
        } else {
            params.update(transX, transY, totalScale);
        }
        return params;
    }


    /**
     * BetterUi: One UI grid position for a (row, col) cell of the 3x3 preview. Cells outside the
     * grid (used for enter/exit animations) continue the same spacing.
     */
    private void getGridPosition(int row, int col, float[] result) {
        if (mIsRtl) {
            col = PREVIEW_GRID_SIZE - 1 - col;
        }
        float spacing = ONEUI_ITEM_SPACING * mAvailableSpace;
        float halfIconSize = (mIconSize * scaleForItem(0, 0)) / 2;
        float center = mAvailableSpace / 2;
        result[0] = center + (col - 1) * spacing - halfIconSize;
        result[1] = center + (row - 1) * spacing - halfIconSize;
    }

    /** BetterUi: One UI fills the 3x3 grid in reading order from the top-left. */
    private void getPosition(int index, int curNumItems, float[] result) {
        getGridPosition(index / PREVIEW_GRID_SIZE, index % PREVIEW_GRID_SIZE, result);
    }

    private float getRadius(int numItems) {
        float radiusDilation = Flags.enableLauncherIconShapes() ? radiusDilationForItems(numItems)
                : MAX_RADIUS_DILATION;
        if (Flags.enableLauncherIconShapes()) {
            // Just give custom radius weights for each # of icons.
            return mRadius * (1 + radiusDilation);
        } else {
            // Increase radius from 0 up to MAX_RADIUS_DILATION as the number of items increases.
            return mRadius * (1 + radiusDilation * (numItems - MIN_NUM_ITEMS_IN_PREVIEW)
                    / (MAX_NUM_ITEMS_IN_PREVIEW - MIN_NUM_ITEMS_IN_PREVIEW));
        }
    }

    /**
     * Calculate Scale for Preview Icons based on current page and number of items in page.
     * @param numItems number of items in page
     * @param page current page of Folder
     * @return scale for icons in Folder
     */
    public float scaleForItem(int numItems, int page) {
        // BetterUi: One UI mini icons are the same size however many apps the folder holds.
        return ONEUI_ITEM_SIZE * mBaselineIconScale;
    }

    private float radiusDilationForItems(int numItems) {
        if (numItems == 3) {
            return 0.15f;
        } else if (numItems == MAX_NUM_ITEMS_IN_PREVIEW) {
            return 0.12f;
        } else {
            return 0;
        }
    }

    public float getIconSize() {
        return mIconSize;
    }
}
