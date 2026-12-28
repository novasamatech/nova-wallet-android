package io.novafoundation.nova.core_db

import android.content.Context
import io.novafoundation.nova.core_db.dao.SwapDao
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapExchangerAOrderLinkLocal
import androidx.room.AutoMigration
import io.novafoundation.nova.core_db.migrations.AddExchangerAAssetIds_81_82
import io.novafoundation.nova.core_db.migrations.RenameExchangerAOrderAttemptId
import io.novafoundation.nova.core_db.dao.ExchangerAOrderDao
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import io.novafoundation.nova.core_db.converters.SwapConverters
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import io.novafoundation.nova.core_db.converters.AssetConverters
import io.novafoundation.nova.core_db.converters.ChainConverters
import io.novafoundation.nova.core_db.converters.CryptoTypeConverters
import io.novafoundation.nova.core_db.converters.CurrencyConverters
import io.novafoundation.nova.core_db.converters.ExchangerAOrderStateConverters
import io.novafoundation.nova.core_db.converters.ExternalApiConverters
import io.novafoundation.nova.core_db.converters.ExternalBalanceTypeConverters
import io.novafoundation.nova.core_db.converters.LongMathConverters
import io.novafoundation.nova.core_db.converters.MetaAccountTypeConverters
import io.novafoundation.nova.core_db.converters.NetworkTypeConverters
import io.novafoundation.nova.core_db.converters.NftConverters
import io.novafoundation.nova.core_db.converters.OperationConverters
import io.novafoundation.nova.core_db.converters.ProxyAccountConverters
import io.novafoundation.nova.core_db.dao.AccountDao
import io.novafoundation.nova.core_db.dao.AccountStakingDao
import io.novafoundation.nova.core_db.dao.AssetDao
import io.novafoundation.nova.core_db.dao.ResponseCacheDao
import io.novafoundation.nova.core_db.dao.BrowserHostSettingsDao
import io.novafoundation.nova.core_db.dao.BrowserTabsDao
import io.novafoundation.nova.core_db.dao.ChainAssetDao
import io.novafoundation.nova.core_db.dao.ChainAssetVisibilityDao
import io.novafoundation.nova.core_db.dao.MetaAccountSettingsDao
import io.novafoundation.nova.core_db.dao.ChainDao
import io.novafoundation.nova.core_db.dao.CoinPriceDao
import io.novafoundation.nova.core_db.dao.ContributionDao
import io.novafoundation.nova.core_db.dao.CurrencyDao
import io.novafoundation.nova.core_db.dao.DappAuthorizationDao
import io.novafoundation.nova.core_db.dao.ExternalBalanceDao
import io.novafoundation.nova.core_db.dao.FavouriteDAppsDao
import io.novafoundation.nova.core_db.dao.AnalyticsEventsDao
import io.novafoundation.nova.core_db.dao.GiftsDao
import io.novafoundation.nova.core_db.dao.GovernanceDAppsDao
import io.novafoundation.nova.core_db.dao.HoldsDao
import io.novafoundation.nova.core_db.dao.LockDao
import io.novafoundation.nova.core_db.dao.MetaAccountDao
import io.novafoundation.nova.core_db.dao.MultisigOperationsDao
import io.novafoundation.nova.core_db.dao.NftDao
import io.novafoundation.nova.core_db.dao.NodeDao
import io.novafoundation.nova.core_db.dao.OperationDao
import io.novafoundation.nova.core_db.dao.PhishingAddressDao
import io.novafoundation.nova.core_db.dao.PhishingSitesDao
import io.novafoundation.nova.core_db.dao.StakingDashboardDao
import io.novafoundation.nova.core_db.dao.StakingRewardPeriodDao
import io.novafoundation.nova.core_db.dao.StakingTotalRewardDao
import io.novafoundation.nova.core_db.dao.StorageDao
import io.novafoundation.nova.core_db.dao.TinderGovDao
import io.novafoundation.nova.core_db.dao.TokenDao
import io.novafoundation.nova.core_db.dao.WalletConnectSessionsDao
import io.novafoundation.nova.core_db.migrations.AddAdditionalFieldToChains_12_13
import io.novafoundation.nova.core_db.migrations.AddBalanceHolds_60_61
import io.novafoundation.nova.core_db.migrations.AddBalanceModesToAssets_51_52
import io.novafoundation.nova.core_db.migrations.AddBrowserHostSettings_34_35
import io.novafoundation.nova.core_db.migrations.AddBrowserTabs_64_65
import io.novafoundation.nova.core_db.migrations.AddBuyProviders_7_8
import io.novafoundation.nova.core_db.migrations.AddChainColor_4_5
import io.novafoundation.nova.core_db.migrations.AddChainForeignKeyForProxy_63_64
import io.novafoundation.nova.core_db.migrations.AddConnectionStateToChains_53_54
import io.novafoundation.nova.core_db.migrations.AddAnalyticsEvents_73_74
import io.novafoundation.nova.core_db.migrations.PerWalletTokenState_74_75
import io.novafoundation.nova.core_db.migrations.AddFieldsToContributions
import io.novafoundation.nova.core_db.migrations.AddContributions_23_24
import io.novafoundation.nova.core_db.migrations.AddCurrencies_18_19
import io.novafoundation.nova.core_db.migrations.AddDAppAuthorizations_1_2
import io.novafoundation.nova.core_db.migrations.AddEnabledColumnToChainAssets_30_31
import io.novafoundation.nova.core_db.migrations.AddEventIdToOperation_47_48
import io.novafoundation.nova.core_db.migrations.AddExternalBalances_45_46
import io.novafoundation.nova.core_db.migrations.AddExtrinsicContentField_37_38
import io.novafoundation.nova.core_db.migrations.AddFavoriteDAppsOrdering_65_66
import io.novafoundation.nova.core_db.migrations.AddFavouriteDApps_9_10
import io.novafoundation.nova.core_db.migrations.AddFungibleNfts_55_56
import io.novafoundation.nova.core_db.migrations.AddGifts_71_72
import io.novafoundation.nova.core_db.migrations.AddGloballyUniqueIdToMetaAccounts_58_59
import io.novafoundation.nova.core_db.migrations.AddGovernanceDapps_25_26
import io.novafoundation.nova.core_db.migrations.AddGovernanceExternalApiToChain_27_28
import io.novafoundation.nova.core_db.migrations.AddGovernanceFlagToChains_24_25
import io.novafoundation.nova.core_db.migrations.AddGovernanceNetworkToExternalApi_33_34
import io.novafoundation.nova.core_db.migrations.AddLegacyAddressPrefix_66_67
import io.novafoundation.nova.core_db.migrations.AddLocalMigratorVersionToChainRuntimes_57_58
import io.novafoundation.nova.core_db.migrations.AddLocks_22_23
import io.novafoundation.nova.core_db.migrations.AddMetaAccountType_14_15
import io.novafoundation.nova.core_db.migrations.AddMultisigCalls_69_70
import io.novafoundation.nova.core_db.migrations.AddMultisigSupportFlag_70_71
import io.novafoundation.nova.core_db.migrations.AddNfts_5_6
import io.novafoundation.nova.core_db.migrations.AddNodeSelectionStrategyField_38_39
import io.novafoundation.nova.core_db.migrations.AddPoolIdToOperations_46_47
import io.novafoundation.nova.core_db.migrations.AddProxyAccount_54_55
import io.novafoundation.nova.core_db.migrations.AddRewardAccountToStakingDashboard_43_44
import io.novafoundation.nova.core_db.migrations.AddRuntimeFlagToChains_36_37
import io.novafoundation.nova.core_db.migrations.AddSellProviders_67_68
import io.novafoundation.nova.core_db.migrations.AddSitePhishing_6_7
import io.novafoundation.nova.core_db.migrations.AddSourceToLocalAsset_28_29
import io.novafoundation.nova.core_db.migrations.AddStakingDashboardItems_41_42
import io.novafoundation.nova.core_db.migrations.AddStakingTypeToTotalRewards_44_45
import io.novafoundation.nova.core_db.migrations.AddSwapOption_48_49
import io.novafoundation.nova.core_db.migrations.AddTransactionVersionToRuntime_50_51
import io.novafoundation.nova.core_db.migrations.AddTransferApisTable_29_30
import io.novafoundation.nova.core_db.migrations.AddTypeExtrasToMetaAccount_68_69
import io.novafoundation.nova.core_db.migrations.AddVersioningToGovernanceDapps_32_33
import io.novafoundation.nova.core_db.migrations.AddWalletConnectSessions_39_40
import io.novafoundation.nova.core_db.migrations.AssetTypes_2_3
import io.novafoundation.nova.core_db.migrations.BetterChainDiffing_8_9
import io.novafoundation.nova.core_db.migrations.ChainNetworkManagement_59_60
import io.novafoundation.nova.core_db.migrations.ChainNetworkManagement_61_62
import io.novafoundation.nova.core_db.migrations.ChainPushSupport_56_57
import io.novafoundation.nova.core_db.migrations.ChangeAsset_3_4
import io.novafoundation.nova.core_db.migrations.ChangeChainNodes_20_21
import io.novafoundation.nova.core_db.migrations.ChangeDAppAuthorization_10_11
import io.novafoundation.nova.core_db.migrations.ChangeSessionTopicToParing_52_53
import io.novafoundation.nova.core_db.migrations.ChangeTokens_19_20
import io.novafoundation.nova.core_db.migrations.ExtractExternalApiToSeparateTable_35_36
import io.novafoundation.nova.core_db.migrations.FixBrokenForeignKeys_31_32
import io.novafoundation.nova.core_db.migrations.FixMigrationConflicts_13_14
import io.novafoundation.nova.core_db.migrations.GovernanceFlagToEnum_26_27
import io.novafoundation.nova.core_db.migrations.NullableSubstrateAccountId_21_22
import io.novafoundation.nova.core_db.migrations.NullableSubstratePublicKey_15_16
import io.novafoundation.nova.core_db.migrations.RefactorOperations_49_50
import io.novafoundation.nova.core_db.migrations.RemoveChainForeignKeyFromChainAccount_11_12
import io.novafoundation.nova.core_db.migrations.RemoveColorFromChains_17_18
import io.novafoundation.nova.core_db.migrations.StakingRewardPeriods_42_43
import io.novafoundation.nova.core_db.migrations.TinderGovBasket_62_63
import io.novafoundation.nova.core_db.migrations.TransferFiatAmount_40_41
import io.novafoundation.nova.core_db.migrations.WatchOnlyChainAccounts_16_17
import io.novafoundation.nova.core_db.model.AccountLocal
import io.novafoundation.nova.core_db.model.AccountStakingLocal
import io.novafoundation.nova.core_db.model.AssetLocal
import io.novafoundation.nova.core_db.model.BalanceHoldLocal
import io.novafoundation.nova.core_db.model.ResponseCacheLocal
import io.novafoundation.nova.core_db.model.ChainAssetVisibilityLocal
import io.novafoundation.nova.core_db.model.MetaAccountSettingsLocal
import io.novafoundation.nova.core_db.model.BalanceLockLocal
import io.novafoundation.nova.core_db.model.BrowserHostSettingsLocal
import io.novafoundation.nova.core_db.model.BrowserTabLocal
import io.novafoundation.nova.core_db.model.CoinPriceLocal
import io.novafoundation.nova.core_db.model.ContributionLocal
import io.novafoundation.nova.core_db.model.CurrencyLocal
import io.novafoundation.nova.core_db.model.DappAuthorizationLocal
import io.novafoundation.nova.core_db.model.ExternalBalanceLocal
import io.novafoundation.nova.core_db.model.FavouriteDAppLocal
import io.novafoundation.nova.core_db.model.GiftLocal
import io.novafoundation.nova.core_db.model.GovernanceDAppLocal
import io.novafoundation.nova.core_db.model.MultisigOperationCallLocal
import io.novafoundation.nova.core_db.model.NftLocal
import io.novafoundation.nova.core_db.model.NodeLocal
import io.novafoundation.nova.core_db.model.PhishingAddressLocal
import io.novafoundation.nova.core_db.model.PhishingSiteLocal
import io.novafoundation.nova.core_db.model.StakingDashboardItemLocal
import io.novafoundation.nova.core_db.model.StakingRewardPeriodLocal
import io.novafoundation.nova.core_db.model.StorageEntryLocal
import io.novafoundation.nova.core_db.model.TinderGovBasketItemLocal
import io.novafoundation.nova.core_db.model.TinderGovVotingPowerLocal
import io.novafoundation.nova.core_db.model.TokenLocal
import io.novafoundation.nova.core_db.model.TotalRewardLocal
import io.novafoundation.nova.core_db.model.WalletConnectPairingLocal
import io.novafoundation.nova.core_db.model.chain.ChainAssetLocal
import io.novafoundation.nova.core_db.model.chain.ChainExplorerLocal
import io.novafoundation.nova.core_db.model.chain.ChainExternalApiLocal
import io.novafoundation.nova.core_db.model.chain.ChainLocal
import io.novafoundation.nova.core_db.model.chain.ChainNodeLocal
import io.novafoundation.nova.core_db.model.chain.ChainRuntimeInfoLocal
import io.novafoundation.nova.core_db.model.chain.NodeSelectionPreferencesLocal
import io.novafoundation.nova.core_db.model.chain.account.ChainAccountLocal
import io.novafoundation.nova.core_db.model.chain.account.MetaAccountLocal
import io.novafoundation.nova.core_db.model.chain.account.ProxyAccountLocal
import io.novafoundation.nova.core_db.model.AnalyticsEventLocal
import io.novafoundation.nova.core_db.model.operation.DirectRewardTypeLocal
import io.novafoundation.nova.core_db.model.operation.EvmTransferTrackingLocal
import io.novafoundation.nova.core_db.model.operation.ExtrinsicTypeLocal
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.PoolRewardTypeLocal
import io.novafoundation.nova.core_db.model.operation.SwapTypeLocal
import io.novafoundation.nova.core_db.model.operation.TransferTypeLocal

@Database(
    version = 83,
    autoMigrations = [
        AutoMigration(from = 75, to = 76),
        AutoMigration(from = 76, to = 77),
        AutoMigration(from = 77, to = 78),
        AutoMigration(from = 78, to = 79, spec = RenameExchangerAOrderAttemptId::class),
        AutoMigration(from = 79, to = 80),
        AutoMigration(from = 80, to = 81),
        AutoMigration(from = 82, to = 83)
    ],
    entities = [
        AccountLocal::class,
        NodeLocal::class,
        AssetLocal::class,
        TokenLocal::class,
        PhishingAddressLocal::class,
        StorageEntryLocal::class,
        AccountStakingLocal::class,
        TotalRewardLocal::class,
        OperationBaseLocal::class,
        EvmTransferTrackingLocal::class,
        TransferTypeLocal::class,
        DirectRewardTypeLocal::class,
        PoolRewardTypeLocal::class,
        ExtrinsicTypeLocal::class,
        SwapTypeLocal::class,
        ChainLocal::class,
        ChainNodeLocal::class,
        ChainAssetLocal::class,
        ChainRuntimeInfoLocal::class,
        ChainExplorerLocal::class,
        ChainExternalApiLocal::class,
        MetaAccountLocal::class,
        ChainAccountLocal::class,
        DappAuthorizationLocal::class,
        NftLocal::class,
        PhishingSiteLocal::class,
        FavouriteDAppLocal::class,
        CurrencyLocal::class,
        BalanceLockLocal::class,
        ContributionLocal::class,
        GovernanceDAppLocal::class,
        BrowserHostSettingsLocal::class,
        WalletConnectPairingLocal::class,
        CoinPriceLocal::class,
        StakingDashboardItemLocal::class,
        StakingRewardPeriodLocal::class,
        ExternalBalanceLocal::class,
        ProxyAccountLocal::class,
        BalanceHoldLocal::class,
        ChainAssetVisibilityLocal::class,
        MetaAccountSettingsLocal::class,
        NodeSelectionPreferencesLocal::class,
        TinderGovBasketItemLocal::class,
        TinderGovVotingPowerLocal::class,
        BrowserTabLocal::class,
        MultisigOperationCallLocal::class,
        GiftLocal::class,
        ResponseCacheLocal::class,
        SwapLocal::class,
        SwapStepLocal::class,
        SwapExchangerAOrderLinkLocal::class,
        ExchangerAOrderLocal::class,
        ExchangerAOrderStatusLocal::class,
        AnalyticsEventLocal::class
    ],
)
@TypeConverters(
    SwapConverters::class,
    LongMathConverters::class,
    NetworkTypeConverters::class,
    OperationConverters::class,
    CryptoTypeConverters::class,
    NftConverters::class,
    MetaAccountTypeConverters::class,
    CurrencyConverters::class,
    AssetConverters::class,
    ExternalApiConverters::class,
    ChainConverters::class,
    ExternalBalanceTypeConverters::class,
    ProxyAccountConverters::class,
    ExchangerAOrderStateConverters::class,
)
abstract class AppDatabase : RoomDatabase() {

    companion object {

        private var instance: AppDatabase? = null

        internal val migrations: Array<Migration> = arrayOf(
            AddDAppAuthorizations_1_2,
            AssetTypes_2_3,
            ChangeAsset_3_4,
            AddChainColor_4_5,
            AddNfts_5_6,
            AddSitePhishing_6_7,
            AddBuyProviders_7_8,
            BetterChainDiffing_8_9,
            AddFavouriteDApps_9_10,
            ChangeDAppAuthorization_10_11,
            RemoveChainForeignKeyFromChainAccount_11_12,
            AddAdditionalFieldToChains_12_13,
            FixMigrationConflicts_13_14,
            AddMetaAccountType_14_15,
            NullableSubstratePublicKey_15_16,
            WatchOnlyChainAccounts_16_17,
            RemoveColorFromChains_17_18,
            AddCurrencies_18_19,
            ChangeTokens_19_20,
            ChangeChainNodes_20_21,
            NullableSubstrateAccountId_21_22,
            AddLocks_22_23,
            AddContributions_23_24,
            AddGovernanceFlagToChains_24_25,
            AddGovernanceDapps_25_26,
            GovernanceFlagToEnum_26_27,
            AddGovernanceExternalApiToChain_27_28,
            AddSourceToLocalAsset_28_29,
            AddTransferApisTable_29_30,
            AddEnabledColumnToChainAssets_30_31,
            FixBrokenForeignKeys_31_32,
            AddVersioningToGovernanceDapps_32_33,
            AddGovernanceNetworkToExternalApi_33_34,
            AddBrowserHostSettings_34_35,
            ExtractExternalApiToSeparateTable_35_36,
            AddRuntimeFlagToChains_36_37,
            AddExtrinsicContentField_37_38,
            AddNodeSelectionStrategyField_38_39,
            AddWalletConnectSessions_39_40,
            TransferFiatAmount_40_41,
            AddStakingDashboardItems_41_42,
            StakingRewardPeriods_42_43,
            AddRewardAccountToStakingDashboard_43_44,
            AddStakingTypeToTotalRewards_44_45,
            AddExternalBalances_45_46,
            AddPoolIdToOperations_46_47,
            AddEventIdToOperation_47_48,
            AddSwapOption_48_49,
            RefactorOperations_49_50,
            AddTransactionVersionToRuntime_50_51,
            AddBalanceModesToAssets_51_52,
            ChangeSessionTopicToParing_52_53,
            AddConnectionStateToChains_53_54,
            AddProxyAccount_54_55,
            AddFungibleNfts_55_56,
            ChainPushSupport_56_57,
            AddLocalMigratorVersionToChainRuntimes_57_58,
            AddGloballyUniqueIdToMetaAccounts_58_59,
            ChainNetworkManagement_59_60,
            AddBalanceHolds_60_61,
            ChainNetworkManagement_61_62,
            TinderGovBasket_62_63,
            AddChainForeignKeyForProxy_63_64,
            AddBrowserTabs_64_65,
            AddFavoriteDAppsOrdering_65_66,
            AddLegacyAddressPrefix_66_67,
            AddSellProviders_67_68,
            AddTypeExtrasToMetaAccount_68_69,
            AddMultisigCalls_69_70,
            AddMultisigSupportFlag_70_71,
            AddGifts_71_72,
            AddFieldsToContributions,
            AddAnalyticsEvents_73_74,
            PerWalletTokenState_74_75,
            AddExchangerAAssetIds_81_82,
        )

        @Synchronized
        fun get(
            context: Context,
            swapConverters: SwapConverters,
        ): AppDatabase {
            if (instance == null) {
                instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "app.db"
                )
                    .addTypeConverter(swapConverters)
                    .addMigrations(*migrations)
                    .build()
            }
            return instance!!
        }
    }

    abstract fun responseCacheDao(): ResponseCacheDao

    abstract fun nodeDao(): NodeDao

    abstract fun userDao(): AccountDao

    abstract fun assetDao(): AssetDao

    abstract fun operationDao(): OperationDao

    abstract fun swapDao(): SwapDao

    abstract fun exchangerAOrderDao(): ExchangerAOrderDao

    abstract fun phishingAddressesDao(): PhishingAddressDao

    abstract fun storageDao(): StorageDao

    abstract fun tokenDao(): TokenDao

    abstract fun accountStakingDao(): AccountStakingDao

    abstract fun stakingTotalRewardDao(): StakingTotalRewardDao

    abstract fun chainDao(): ChainDao

    abstract fun chainAssetVisibilityDao(): ChainAssetVisibilityDao

    abstract fun metaAccountSettingsDao(): MetaAccountSettingsDao

    abstract fun chainAssetDao(): ChainAssetDao

    abstract fun metaAccountDao(): MetaAccountDao

    abstract fun dAppAuthorizationDao(): DappAuthorizationDao

    abstract fun nftDao(): NftDao

    abstract fun phishingSitesDao(): PhishingSitesDao

    abstract fun favouriteDAppsDao(): FavouriteDAppsDao

    abstract fun currencyDao(): CurrencyDao

    abstract fun lockDao(): LockDao

    abstract fun contributionDao(): ContributionDao

    abstract fun governanceDAppsDao(): GovernanceDAppsDao

    abstract fun browserHostSettingsDao(): BrowserHostSettingsDao

    abstract fun walletConnectSessionsDao(): WalletConnectSessionsDao

    abstract fun stakingDashboardDao(): StakingDashboardDao

    abstract fun coinPriceDao(): CoinPriceDao

    abstract fun stakingRewardPeriodDao(): StakingRewardPeriodDao

    abstract fun externalBalanceDao(): ExternalBalanceDao

    abstract fun holdsDao(): HoldsDao

    abstract fun tinderGovDao(): TinderGovDao

    abstract fun browserTabsDao(): BrowserTabsDao

    abstract fun multisigOperationsDao(): MultisigOperationsDao

    abstract fun giftsDao(): GiftsDao

    abstract fun analyticsEventsDao(): AnalyticsEventsDao
}
