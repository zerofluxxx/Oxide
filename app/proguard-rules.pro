# Room instantiates generated database classes by reflection; keep their constructors.
-keep class * extends androidx.room.RoomDatabase {
    public <init>();
}
