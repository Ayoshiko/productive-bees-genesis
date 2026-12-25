package com.ayoshiko.productivebeesgenesis.apiary;

/**
 * 本轮资源准备、已付产物交付与各蜂种分组结算共用的升级和路由状态。
 * 机器在服务端同步推进，下一轮按需要重新采集，以反映升级和路由变化。
 *
 * @param geneSamplerCount            基因采样器已安装数量
 * @param geneTypeOnly                是否仅采样 TYPE 基因
 * @param geneFullPurity              是否将采样基因直接提升为 100% 纯度
 * @param productivityMultiplier      生产力倍率
 * @param discardUselessByproducts    是否安装了无用副产物升级
 * @param hasCombBlockUpgrade         是否安装了蜜脾块（BLOCK/Ω）升级
 * @param hasEssenceConversionUpgrade 是否安装了精华转化升级
 * @param directAeOutputEnabled       per-tile 直连 AE 输出开关
 * @param directContainerOutputEnabled per-tile 产物直通相邻容器开关
 * @param centrifugeDirectTransferEnabled 离心机优先 + 直接弹出同时开启（产物直连离心机）
 */
record ApiaryBatchUpgradeSnapshot(
		int geneSamplerCount,
		boolean geneTypeOnly,
		boolean geneFullPurity,
		float productivityMultiplier,
		boolean discardUselessByproducts,
		boolean hasCombBlockUpgrade,
		boolean hasEssenceConversionUpgrade,
		boolean directAeOutputEnabled,
		boolean directContainerOutputEnabled,
		boolean centrifugeDirectTransferEnabled) {

	/**
	 * 采集当前机器级状态。
	 *
	 * @param apiary         蜂箱方块实体
	 * @param upgradeHandler 升级处理器（所有倍率查询经其缓存）
	 * @return 本轮 flush 共享的只读快照
	 */
	static ApiaryBatchUpgradeSnapshot capture(TileEntityMekApiary apiary, ApiaryUpgradeHandler upgradeHandler) {
		return new ApiaryBatchUpgradeSnapshot(
				upgradeHandler.getGeneSamplerCount(),
				apiary.getPbUpgradeInstalledCount(PbUpgradeType.GENE_TYPE_ONLY) > 0,
				apiary.getPbUpgradeInstalledCount(PbUpgradeType.GENE_FULL_PURITY) > 0,
				upgradeHandler.getProductivityMultiplier(),
				apiary.getPbUpgradeInstalledCount(PbUpgradeType.USELESS_BYPRODUCT) > 0,
				upgradeHandler.hasCombBlockUpgrade(),
				apiary.getPbUpgradeInstalledCount(PbUpgradeType.ESSENCE_CONVERSION) > 0,
				apiary.isDirectAeOutputEnabled(),
				apiary.isDirectContainerOutputEnabled(),
				apiary.isCentrifugePriorityEnabled() && apiary.isDirectEjectEnabled());
	}
}
