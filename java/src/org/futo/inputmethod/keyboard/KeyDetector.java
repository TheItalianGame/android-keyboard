/*
 * Copyright (C) 2010 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.futo.inputmethod.keyboard;

import android.content.Context;
import android.graphics.Rect;

import org.futo.inputmethod.latin.settings.Settings;
import org.futo.inputmethod.latin.settings.SettingsValues;
import org.futo.inputmethod.latin.common.Constants;
import org.futo.inputmethod.latin.uix.DataStoreHelper;
import org.futo.inputmethod.latin.uix.settings.pages.PowerTypingSettings;

import java.util.Set;
import java.util.Map;
import java.util.Collections;

import javax.annotation.Nullable;

/**
 * This class handles key detection.
 */
public class KeyDetector {
    private final int mKeyHysteresisDistanceSquared;
    private final int mKeyHysteresisDistanceForSlidingModifierSquared;

    private Keyboard mKeyboard;
    private int mCorrectionX;
    private int mCorrectionY;
    @Nullable
    private final Context mContext;

    @Nullable
    private volatile Set<Integer> mBoostedCodePoints;
    private final NextKeyPredictor mNextKeyPredictor = new NextKeyPredictor();

    public NextKeyPredictor getNextKeyPredictor() { return mNextKeyPredictor; }

    public KeyDetector() {
        this(null, 0.0f /* keyHysteresisDistance */,
                0.0f /* keyHysteresisDistanceForSlidingModifier */);
    }

    /**
     * Key detection object constructor with key hysteresis distances.
     *
     * @param keyHysteresisDistance if the pointer movement distance is smaller than this, the
     * movement will not be handled as meaningful movement. The unit is pixel.
     * @param keyHysteresisDistanceForSlidingModifier the same parameter for sliding input that
     * starts from a modifier key such as shift and symbols key.
     */
    public KeyDetector(final float keyHysteresisDistance,
            final float keyHysteresisDistanceForSlidingModifier) {
        this(null, keyHysteresisDistance, keyHysteresisDistanceForSlidingModifier);
    }

    public KeyDetector(@Nullable final Context context, final float keyHysteresisDistance,
            final float keyHysteresisDistanceForSlidingModifier) {
        mContext = context == null ? null : context.getApplicationContext();
        mKeyHysteresisDistanceSquared = (int)(keyHysteresisDistance * keyHysteresisDistance);
        mKeyHysteresisDistanceForSlidingModifierSquared = (int)(
                keyHysteresisDistanceForSlidingModifier * keyHysteresisDistanceForSlidingModifier);
    }

    public void setKeyboard(final Keyboard keyboard, final float correctionX,
            final float correctionY) {
        if (keyboard == null) {
            throw new NullPointerException();
        }
        mCorrectionX = (int)correctionX;
        mCorrectionY = (int)correctionY;
        mKeyboard = keyboard;
    }

    public int getKeyHysteresisDistanceSquared(final boolean isSlidingFromModifier) {
        return isSlidingFromModifier
                ? mKeyHysteresisDistanceForSlidingModifierSquared : mKeyHysteresisDistanceSquared;
    }

    public int getTouchX(final int x) {
        return x + mCorrectionX;
    }

    // TODO: Remove vertical correction.
    public int getTouchY(final int y) {
        return y + mCorrectionY;
    }

    public Keyboard getKeyboard() {
        return mKeyboard;
    }

    public boolean alwaysAllowsKeySelectionByDraggingFinger() {
        return false;
    }

    private boolean isAdaptiveTouchEnabled() {
        return mContext != null && DataStoreHelper.getSetting(PowerTypingSettings.AdaptiveTouch);
    }

    private int getAdaptiveTouchX(final Key key, final int touchX) {
        if (!isAdaptiveTouchEnabled()) return touchX;
        final AdaptiveTouchOffset offset = AdaptiveTouchModel.get(mContext, key.getCode());
        return touchX - Math.round(offset.getX() * key.getWidth());
    }

    private int getAdaptiveTouchY(final Key key, final int touchY) {
        if (!isAdaptiveTouchEnabled()) return touchY;
        final AdaptiveTouchOffset offset = AdaptiveTouchModel.get(mContext, key.getCode());
        return touchY - Math.round(offset.getY() * key.getHeight());
    }

    private AdaptiveHitboxExpansion getAdaptiveHitboxExpansion(final Key key) {
        if (!isAdaptiveTouchEnabled()
                || !DataStoreHelper.getSetting(PowerTypingSettings.AdaptiveKeyResizing)
                || !Character.isLetterOrDigit(key.getCode())) {
            return null;
        }
        return AdaptiveTouchModel.getHitboxExpansion(mContext, key.getCode(),
                DataStoreHelper.getSetting(PowerTypingSettings.AdaptiveKeyGrowth));
    }

    private boolean isOnAdaptiveKey(final Key key, final int x, final int y,
            @Nullable final AdaptiveHitboxExpansion expansion) {
        if (expansion == null) return key.isOnKey(x, y);
        final Rect hitBox = key.getHitBox();
        final int extraLeft = Math.round(expansion.getLeft() * key.getWidth());
        final int extraRight = Math.round(expansion.getRight() * key.getWidth());
        final int extraTop = Math.round(expansion.getTop() * key.getHeight());
        final int extraBottom = Math.round(expansion.getBottom() * key.getHeight());
        return x >= hitBox.left - extraLeft && x < hitBox.right + extraRight
                && y >= hitBox.top - extraTop && y < hitBox.bottom + extraBottom;
    }

    private float getAdaptiveDistance(final Key key, final int x, final int y,
            @Nullable final AdaptiveHitboxExpansion expansion, final float probability,
            final boolean dictionaryFallback) {
        final float dx = (x - (key.getX() + key.getWidth() * 0.5f))
                / Math.max(1.0f, key.getWidth());
        final float dy = (y - (key.getY() + key.getHeight() * 0.5f))
                / Math.max(1.0f, key.getHeight());
        final float horizontalGrowth = expansion == null ? 0.0f
                : dx < 0 ? expansion.getLeft() : expansion.getRight();
        final float verticalGrowth = expansion == null ? 0.0f
                : dy < 0 ? expansion.getTop() : expansion.getBottom();
        return AdaptiveKeyScoring.score(dx, dy, horizontalGrowth, verticalGrowth,
                probability, dictionaryFallback);
    }

    public void recordTouch(@Nullable final Key key, final int x, final int y) {
        final SettingsValues settings = Settings.getInstance().getCurrent();
        if (key == null || !key.isEnabled() || !isAdaptiveTouchEnabled()
                || settings == null || !settings.mUsePersonalizedDicts
                || settings.mInputAttributes.mNoLearning || settings.mInputAttributes.mIsPasswordField) {
            AdaptiveTouchModel.cancelCorrectionLearning();
            return;
        }
        final int code = key.getCode();
        if (code == Constants.CODE_DELETE) {
            AdaptiveTouchModel.noteBackspace();
            return;
        }
        if (!Character.isLetterOrDigit(code)) {
            // Shift and other modifiers may be part of a correction. Text boundaries end it.
            if (code == Constants.CODE_SPACE || code == Constants.CODE_ENTER || code > 0) {
                AdaptiveTouchModel.noteWordBoundary(mContext);
            }
            return;
        }
        final int touchX = getTouchX(x);
        final int touchY = getTouchY(y);
        final float normalizedX = (touchX - (key.getX() + key.getWidth() * 0.5f))
                / Math.max(1.0f, key.getWidth());
        final float normalizedY = (touchY - (key.getY() + key.getHeight() * 0.5f))
                / Math.max(1.0f, key.getHeight());
        final AdaptiveCorrectionCandidate correction = AdaptiveTouchModel.prepareLetter(
                mContext, DataStoreHelper.getSetting(PowerTypingSettings.AdaptiveCorrectionLearning));
        float correctedX = 0.0f;
        float correctedY = 0.0f;
        if (correction != null) {
            correctedX = (correction.getTouchX() - (key.getX() + key.getWidth() * 0.5f))
                    / Math.max(1.0f, key.getWidth());
            correctedY = (correction.getTouchY() - (key.getY() + key.getHeight() * 0.5f))
                    / Math.max(1.0f, key.getHeight());
        }
        AdaptiveTouchModel.noteLetterTouch(mContext, code, touchX, touchY,
                normalizedX, normalizedY, correctedX, correctedY, correction != null);
    }

    public void recordRepeatedBackspaceForCorrection() {
        // Held delete can remove several characters or a whole selection per event.
        AdaptiveTouchModel.cancelCorrectionLearning();
    }

    /**
     * Detect the key whose hitbox the touch point is in.
     *
     * @param x The x-coordinate of a touch point
     * @param y The y-coordinate of a touch point
     * @return the key that the touch point hits.
     */
    public Key detectHitKey(final int x, final int y) {
        if (mKeyboard == null) {
            return null;
        }
        final int touchX = getTouchX(x);
        final int touchY = getTouchY(y);

        float minDistance = Float.POSITIVE_INFINITY;
        Key primaryKey = null;

        final SettingsValues settingsValues = Settings.getInstance().getCurrent();
        final boolean usePrediction = settingsValues != null
                && settingsValues.mUseDictionaryKeyBoosting
                && settingsValues.mAutoCorrectionEnabledPerTextFieldSettings
                && !settingsValues.mInputAttributes.mIsPasswordField;
        final Map<Integer, Float> probabilities = usePrediction
                && settingsValues.mTransformerPredictionEnabled
                ? mNextKeyPredictor.snapshot() : Collections.emptyMap();
        final Set<Integer> boosted = usePrediction ? mBoostedCodePoints : null;
        final boolean adaptive = isAdaptiveTouchEnabled();

        // Preserve space, punctuation and action keys at their actual hitboxes.
        for (final Key key : mKeyboard.getNearestKeys(touchX, touchY)) {
            if (!Character.isLetterOrDigit(key.getCode()) && key.isOnKey(touchX, touchY)) {
                final float distance = key.distanceToCenter(touchX, touchY);
                if (distance < minDistance) {
                    minDistance = distance;
                    primaryKey = key;
                }
            }
        }
        if (primaryKey != null) return primaryKey;

        for (final Key key : mKeyboard.getNearestKeys(touchX, touchY)) {
            final int adaptedX = getAdaptiveTouchX(key, touchX);
            final int adaptedY = getAdaptiveTouchY(key, touchY);
            final AdaptiveHitboxExpansion expansion = getAdaptiveHitboxExpansion(key);
            final int code = Character.toLowerCase(key.getCode());
            final float probability = probabilities.containsKey(code) ? probabilities.get(code) : 0.0f;
            final boolean fallback = probabilities.isEmpty() && boosted != null
                    && (boosted.contains(code) || boosted.contains(Character.toUpperCase(code)));
            final Rect hitBox = key.getHitBox();
            final boolean predictedNeighbor = Character.isLetterOrDigit(code)
                    && (probability > 0.0f || fallback)
                    && adaptedX >= hitBox.left - key.getWidth() * 0.18f
                    && adaptedX < hitBox.right + key.getWidth() * 0.18f
                    && adaptedY >= hitBox.top - key.getHeight() * 0.18f
                    && adaptedY < hitBox.bottom + key.getHeight() * 0.18f;
            // Retain the original area too: independently shifted keys must not create dead gaps.
            if (!key.isOnKey(touchX, touchY)
                    && !isOnAdaptiveKey(key, adaptedX, adaptedY, expansion)
                    && !predictedNeighbor) continue;
            final float distance = adaptive || usePrediction
                    ? getAdaptiveDistance(key, adaptedX, adaptedY, expansion, probability, fallback)
                    : key.distanceToCenter(touchX, touchY);
            if (primaryKey == null || distance < minDistance
                    || (distance == minDistance && key.getCode() > primaryKey.getCode())) {
                minDistance = distance;
                primaryKey = key;
            }
        }
        return primaryKey;
    }

    public void updateBoostedCodePoints(@Nullable Set<Integer> validNextCodePoints) {
        mBoostedCodePoints = validNextCodePoints;
    }
}
