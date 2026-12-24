package github.kasuminova.ssoptimizer.mapping;

/** Mixin 注解使用的编译期签名常量，成员名与描述符须与 named 映射一致。 */
public final class GameMixinSignatures {
    private GameMixinSignatures() {
    }

    public static final class CampaignSaveProgressDialog {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.save.CampaignSaveProgressDialog";
        public static final String STRING_CONSTRUCTOR = "<init>(Ljava/lang/String;)V";
        public static final String REPORT_PROGRESS_WITH_TEXT = "reportProgress(Ljava/lang/String;F)V";
        public static final String REPORT_PROGRESS = "reportProgress(F)V";

        private CampaignSaveProgressDialog() {
        }
    }

    public static final class SaveProgressOutputStream {
        public static final String TARGET_CLASS = "com.fs.starfarer.util.SaveProgressOutputStream";
        public static final String PROGRESS_CONSTRUCTOR = "<init>(Ljava/io/OutputStream;JFFLcom/fs/starfarer/campaign/save/CampaignSaveProgressDialog;)V";
        public static final String WRITE_BYTES = "write([BII)V";
        public static final String CLOSE = "close()V";
        public static final String WRITTEN_BYTES_FIELD = "writtenBytes";

        private SaveProgressOutputStream() {
        }
    }

    public static final class SaveProgressInputStream {
        public static final String TARGET_CLASS = "com.fs.starfarer.util.SaveProgressInputStream";
        public static final String UPDATE_PROGRESS = "updateProgress(Z)V";
        public static final String MARK_COMPLETE = "markComplete()V";

        private SaveProgressInputStream() {
        }
    }

    public static final class CampaignGameManager {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.save.CampaignGameManager";
        public static final String LOAD_GAME = "loadGame(Ljava/lang/String;Lcom/fs/starfarer/campaign/CampaignListener;Lcom/fs/starfarer/campaign/CampaignEngine$CampaignUI;ZZ)Ljava/lang/String;";
        public static final String SAVE_GAME = "saveGame(Lcom/fs/starfarer/campaign/CampaignEngine$CampaignUI;JZ)Ljava/lang/String;";
        public static final String MOD_PLUGIN_ON_GAME_LOAD = "Lcom/fs/starfarer/api/ModPlugin;onGameLoad(Z)V";
        public static final String ENGINE_SET_INSTANCE =
                "Lcom/fs/starfarer/campaign/CampaignEngine;setInstance(Lcom/fs/starfarer/campaign/CampaignEngine;)V";

        private CampaignGameManager() {
        }
    }

    public static final class SaveXmlDriver {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.save.CampaignGameManager$SaveXMLDriver";
        public static final String CREATE_WRITER = "createWriter(Ljava/io/OutputStream;)Lcom/thoughtworks/xstream/io/HierarchicalStreamWriter;";
        public static final String CREATE_READER = "createReader(Ljava/io/InputStream;)Lcom/thoughtworks/xstream/io/HierarchicalStreamReader;";

        private SaveXmlDriver() {
        }
    }

    public static final class CommodityOnMarket {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.econ.CommodityOnMarket";
        public static final String ADD_TRADE_MOD = "addTradeMod(Ljava/lang/String;FF)V";
        public static final String ADD_TRADE_MOD_PLUS = "addTradeModPlus(Ljava/lang/String;FF)V";
        public static final String ADD_TRADE_MOD_MINUS = "addTradeModMinus(Ljava/lang/String;FF)V";
        public static final String REAPPLY_EVENT_MOD = "reapplyEventMod()V";
        public static final String GET_AVAILABLE = "getAvailable()I";
        public static final String GET_AVAILABLE_STAT = "getAvailableStat()Lcom/fs/starfarer/api/combat/MutableStatWithTempMods;";
        public static final String REAPPLY_EVENT_MOD_TARGET = "Lcom/fs/starfarer/campaign/econ/CommodityOnMarket;reapplyEventMod()V";

        private CommodityOnMarket() {
        }
    }

    public static final class Market {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.econ.Market";
        public static final String ADVANCE = "advance(F)V";

        private Market() {
        }
    }

    public static final class Economy {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.econ.Economy";
        public static final String ADVANCE = "advance(F)V";
        public static final String MARKET_ADVANCE_TARGET =
                "Lcom/fs/starfarer/api/campaign/econ/MarketAPI;advance(F)V";
        public static final String SET_LOCATION_CACHE_NEEDS_UPDATE_TARGET =
                "Lcom/fs/starfarer/campaign/econ/reach/ReachEconomy;setLocationCacheNeedsUpdate(Z)V";

        private Economy() {
        }
    }

    public static final class ReachEconomy {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.econ.reach.ReachEconomy";
        public static final String UPDATE_LOCATION_MAP = "updateLocationMap()V";

        private ReachEconomy() {
        }
    }

    public static final class ListenerManager {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.ListenerManager";

        private ListenerManager() {
        }
    }

    public static final class StarfarerLauncher {
        public static final String TARGET_CLASS = "com.fs.starfarer.StarfarerLauncher";
        public static final String LAUNCH_GAME = "launchGame(ZZLjava/lang/String;Ljava/lang/String;)V";
        public static final String GET_JAR_FILES_TARGET =
                "Lcom/fs/starfarer/loading/scripts/ScriptStore;getJarFiles()Ljava/util/List;";

        private StarfarerLauncher() {
        }
    }

    public static final class MutableStat {
        public static final String TARGET_CLASS = "com.fs.starfarer.api.combat.MutableStat";
        public static final String NEEDS_RECOMPUTE_FIELD =
                "Lcom/fs/starfarer/api/combat/MutableStat;needsRecompute:Z";

        private MutableStat() {
        }
    }

    public static final class MutableStatWithTempMods {
        public static final String TARGET_CLASS = "com.fs.starfarer.api.combat.MutableStatWithTempMods";

        private MutableStatWithTempMods() {
        }
    }

    public static final class BaseIndustry {
        public static final String TARGET_CLASS = "com.fs.starfarer.api.impl.campaign.econ.impl.BaseIndustry";

        private BaseIndustry() {
        }
    }

    public static final class SoundManager {
        public static final String TARGET_CLASS = "sound.SoundManager";
        public static final String LOAD_OBJECT_FAMILY = "loadObjectFamily(Ljava/lang/String;)Lsound/Audio;";
        public static final String LOAD_O00000_FAMILY = "loadO00000Family(Ljava/lang/String;)Lsound/Audio;";
        public static final String LOAD_O_ACCENT_FAMILY = "loadOAccentFamily(Ljava/lang/String;)Lsound/Audio;";
        public static final String LOAD_OBJECT_FAMILY_FROM_STREAM =
                "loadObjectFamilyFromStream(Ljava/lang/String;Ljava/io/InputStream;)Lsound/Audio;";
        public static final String LOAD_O00000_FAMILY_FROM_STREAM =
                "loadO00000FamilyFromStream(Ljava/lang/String;Ljava/io/InputStream;)Lsound/Audio;";
        public static final String LOAD_O_ACCENT_FAMILY_FROM_STREAM =
                "loadOAccentFamilyFromStream(Ljava/lang/String;Ljava/io/InputStream;)Lsound/Audio;";

        private SoundManager() {
        }
    }

    public static final class OggDecoder {
        public static final String TARGET_CLASS = "sound.OggDecoder";
        public static final String DECODE = "decode(Ljava/io/InputStream;)Lsound/OggData;";

        private OggDecoder() {
        }
    }

    public static final class ResourceLoaderState {
        public static final String TARGET_CLASS = "com.fs.starfarer.loading.ResourceLoaderState";
        public static final String IMPACT_SOUND_PLAYER_LOAD_SOUND_SETS_TARGET =
                "Lcom/fs/starfarer/combat/entities/ship/ImpactSoundPlayer;loadSoundSets()V";

        private ResourceLoaderState() {
        }
    }

    public static final class CampaignFleetMemberView {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.fleet.CampaignFleetMemberView";
        public static final String ADVANCE = "advance(FLcom/fs/starfarer/campaign/fleet/CampaignFleetView;)V";
        public static final String RENDER_WEAPONS =
                "renderWeapons(Lcom/fs/starfarer/campaign/fleet/FleetMember;FFFFFZ)V";
        public static final String COLOR_SHIFTER_ADVANCE_TARGET = "Lcom/fs/starfarer/util/ColorShifter;advance(F)V";
        public static final String VALUE_SHIFTER_ADVANCE_TARGET = "Lcom/fs/starfarer/util/ValueShifter;advance(F)V";
        public static final String FLEET_GET_TRAVEL_SPEED_TARGET =
                "Lcom/fs/starfarer/campaign/fleet/CampaignFleet;getTravelSpeed()F";
        public static final String FLEET_IS_IN_CURRENT_LOCATION_TARGET =
                "Lcom/fs/starfarer/campaign/fleet/CampaignFleet;isInCurrentLocation()Z";
        public static final String IS_JITTERING_TARGET =
                "Lcom/fs/starfarer/campaign/fleet/CampaignFleetMemberView;isJittering()Z";

        private CampaignFleetMemberView() {
        }
    }

    public static final class CampaignFleetView {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.fleet.CampaignFleetView";
        public static final String ADVANCE = "advance(F)V";
        public static final String CONTRAIL_ADVANCE_TARGET = "Lcom/fs/starfarer/campaign/fleet/ContrailEngineV2;advance(F)V";
        public static final String CONTRAIL_RENDER_TARGET = "Lcom/fs/starfarer/campaign/fleet/ContrailEngineV2;render(F)V";

        private CampaignFleetView() {
        }
    }

    public static final class CampaignFleet {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.fleet.CampaignFleet";
        public static final String ADVANCE = "advance(F)V";
        public static final String UPDATE_COUNTS = "updateCounts()V";

        private CampaignFleet() {
        }
    }

    public static final class HullVariantSpec {
        public static final String GET_ALL_MODS_TARGET =
                "Lcom/fs/starfarer/loading/specs/HullVariantSpec;getAllMods()Ljava/util/List;";

        private HullVariantSpec() {
        }
    }

    public static final class BaseCampaignEntity {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.BaseCampaignEntity";
        public static final String ADVANCE = "advance(F)V";
        public static final String GET_CONTACT_INDICATOR_TARGET =
                "Lcom/fs/starfarer/campaign/BaseCampaignEntity;getContactIndicator()Lcom/fs/starfarer/campaign/SensorContactIndicatorManager;";
        public static final String CONTACT_INDICATOR_ADVANCE_TARGET =
                "Lcom/fs/starfarer/campaign/SensorContactIndicatorManager;advance(F)V";

        private BaseCampaignEntity() {
        }
    }

    public static final class CampaignLocationMapCanvas {
        public static final String TARGET_CLASS = "com.fs.starfarer.coreui.CampaignLocationMapCanvas";
        public static final String RENDER_STUFF = "renderStuff(FZ)V";
        public static final String SET_RETAIN_ALL_TARGET = "Ljava/util/Set;retainAll(Ljava/util/Collection;)Z";

        private CampaignLocationMapCanvas() {
        }
    }

    public static final class CampaignEngine {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.CampaignEngine";
        public static final String ADVANCE = "advance(FLcom/fs/starfarer/util/InputEventList;)V";
        public static final String READ_RESOLVE = "readResolve()Ljava/lang/Object;";
        public static final String REPORT_BATTLE_OCCURRED =
                "reportBattleOccurred(Lcom/fs/starfarer/api/campaign/CampaignFleetAPI;Lcom/fs/starfarer/api/campaign/BattleAPI;)V";
        public static final String GET_EVENT_LISTENERS_TARGET =
                "Lcom/fs/starfarer/api/campaign/CampaignFleetAPI;getEventListeners()Ljava/util/List;";
        public static final String GET_ENTITY_BY_ID =
                "getEntityById(Ljava/lang/String;)Lcom/fs/starfarer/api/campaign/SectorEntityToken;";
        public static final String REBUILD_ID_TO_ENTITY_MAP = "rebuildIDToEntityMap()V";
        public static final String OBJECT_ADDED = "objectAdded(Ljava/lang/Object;)V";
        public static final String OBJECT_REMOVED = "objectRemoved(Ljava/lang/Object;)V";
        public static final String READD_CHANGE_LISTENERS = "readdChangeListeners()V";

        private CampaignEngine() {
        }
    }

    public static final class FactionManager {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.FactionManager";
        public static final String GET_PLAYER_FACTION = "getPlayerFaction";
        public static final String GET_FACTION = "getFaction";
        public static final String GET_ALL_FACTIONS = "getAllFactions";

        private FactionManager() {
        }
    }

    public static final class BaseTiledTerrain {
        public static final String TARGET_CLASS = "com.fs.starfarer.api.impl.campaign.terrain.BaseTiledTerrain";
        public static final String TILE_RANDOM_NEW = "java/util/Random";

        private BaseTiledTerrain() {
        }
    }

    public static final class HyperspaceTerrainPlugin {
        public static final String TARGET_CLASS = "com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin";
        public static final String TILE_RANDOM_NEW = "java/util/Random";

        private HyperspaceTerrainPlugin() {
        }
    }

    public static final class TextFieldIme {
        public static final String TEXT_FIELD_API_DESC = "Lcom/fs/starfarer/api/ui/TextFieldAPI;";
        public static final String ADD_TEXT_FIELD = "addTextField";
        public static final String CREATE_TEXT_FIELD = "createTextField";
        public static final String GRAB_FOCUS = "grabFocus";
        public static final String GRAB_FOCUS_DESC = "(Z)V";
        public static final String RELEASE_FOCUS = "releaseFocus";
        public static final String RELEASE_FOCUS_DESC = "(Lcom/fs/starfarer/util/InputEvent;)V";
        public static final String TEXT_FIELD_FOCUS_HOOK_DESC = "(Lcom/fs/starfarer/api/ui/TextFieldAPI;)V";
        public static final String FOCUSED_COMPONENT_DESC = "(Lcom/fs/starfarer/ui/FocusedComponent;)V";
        public static final String ADD_FOCUSED_COMPONENT = "addFocusedComponent" + FOCUSED_COMPONENT_DESC;
        public static final String SET_FOCUSED_COMPONENT = "setFocusedComponent" + FOCUSED_COMPONENT_DESC;
        public static final String RELEASE_FOCUS_WITH_OWNER_CHECK =
                "releaseFocusWithOwnerCheck" + FOCUSED_COMPONENT_DESC;
        public static final String RELEASE_FOCUS_IF_CURRENT = "releaseFocusIfCurrent" + FOCUSED_COMPONENT_DESC;
        public static final String REMOVE_FOCUSED_COMPONENT = "removeFocusedComponent" + FOCUSED_COMPONENT_DESC;
        public static final String CLEAR_FOCUSED_COMPONENTS = "clearFocusedComponents()V";
        public static final String SET_FOCUSED_COMPONENTS = "setFocusedComponents(Ljava/util/List;)V";

        private TextFieldIme() {
        }
    }

    public static final class BaseLocation {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.BaseLocation";
        public static final String ADVANCE = "advance(FLcom/fs/starfarer/util/InputEventList;)V";
        public static final String ADVANCE_EVEN_IF_PAUSED =
                "advanceEvenIfPaused(FLcom/fs/starfarer/util/InputEventList;)V";

        private BaseLocation() {
        }
    }

    public static final class TacticalModule {
        public static final String TARGET_CLASS = "com.fs.starfarer.campaign.ai.TacticalModule";
        public static final String ADVANCE = "advance(F)V";
        public static final String GET_LIST_TARGET =
                "Lcom/fs/util/container/repo/ObjectRepository;getList(Ljava/lang/Class;)Ljava/util/List;";
        public static final String FLEET_GET_FLEET_POINTS_TARGET =
                "Lcom/fs/starfarer/campaign/fleet/CampaignFleet;getFleetPoints()I";
        public static final String PICK_ENCOUNTER_OPTION =
                "pickEncounterOption(Lcom/fs/starfarer/api/campaign/FleetEncounterContextPlugin;Lcom/fs/starfarer/api/campaign/CampaignFleetAPI;Z)Lcom/fs/starfarer/api/campaign/ai/CampaignFleetAIAPI$EncounterOption;";

        private TacticalModule() {
        }
    }

    public static final class DModManager {
        public static final String TARGET_CLASS = "com.fs.starfarer.api.impl.campaign.DModManager";
        public static final String GET_NUM_DMODS =
                "getNumDMods(Lcom/fs/starfarer/api/combat/ShipVariantAPI;)I";

        private DModManager() {
        }
    }

    public static final class PositionImpl {
        public static final String TARGET_CLASS = "com.fs.starfarer.ui.PositionImpl";

        private PositionImpl() {
        }
    }

    public static final class FleetLogisticsResourceRow {
        public static final String TARGET_CLASS = "com.fs.starfarer.coreui.FleetLogisticsPanel$LogisticsResourceRow";
        public static final String CTOR_FULL =
                "<init>(Ljava/lang/String;FFLjava/lang/String;ZLcom/fs/starfarer/coreui/FleetLogisticsPanel$LogisticsValueProvider;)V";

        private FleetLogisticsResourceRow() {
        }
    }

    public static final class MusicManager {
        public static final String TARGET_CLASS = "com.fs.starfarer.MusicManager";
        public static final String STOP_ALL_LOOPS = "stopAllLoops()V";
        public static final String RESUME_CURRENT_MUSIC = "resumeCurrentMusic()V";

        private MusicManager() {
        }
    }

    public static final class MusicPollingRunnable {
        public static final String TARGET_CLASS = "com.fs.starfarer.MusicManager$MusicPollingRunnable";
        public static final String RUN = "run()V";
        public static final String IS_MUSIC_ENABLED_TARGET =
                "Lcom/fs/starfarer/settings/StarfarerSettings;isMusicEnabled()Z";

        private MusicPollingRunnable() {
        }
    }

    public static final class SoundMusicManager {
        public static final String TARGET_CLASS = "sound.MusicManager";
        public static final String SHUTDOWN = "shutdown(I)V";

        private SoundMusicManager() {
        }
    }

    public static final class SoundMusic {
        public static final String TARGET_CLASS = "sound.Music";
        public static final String IS_DONE = "isDone()Z";
        public static final String STREAM_IS_FINISHED_TARGET = "Lsound/StreamingAudioSource;isFinished()Z";

        private SoundMusic() {
        }
    }
}