package com.ayoshiko.productivebeesgenesis.apiary;

import java.util.Arrays;

/** 服务端生产与声音共用工作数。单槽失败可以在本轮结算时撤销先前的激活。 */
final class ApiaryBeeActivationCounter {
	private final boolean[] active;
	private int workingCount;

	ApiaryBeeActivationCounter(int beeSlotCount) {
		active = new boolean[beeSlotCount];
	}

	void onBeeActivated(int slotIndex) {
		if (!active[slotIndex]) {
			active[slotIndex] = true;
			workingCount++;
		}
	}

	void onBeeDeactivated(int slotIndex) {
		if (active[slotIndex]) {
			active[slotIndex] = false;
			workingCount--;
		}
	}

	boolean hasActiveBee() {
		return workingCount > 0;
	}

	int getWorkingCount() {
		return workingCount;
	}

	void deactivateAll() {
		if (workingCount > 0) {
			Arrays.fill(active, false);
			workingCount = 0;
		}
	}
}
