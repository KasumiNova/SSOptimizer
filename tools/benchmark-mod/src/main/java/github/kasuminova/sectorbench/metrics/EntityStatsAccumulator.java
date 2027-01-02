package github.kasuminova.sectorbench.metrics;

public final class EntityStatsAccumulator {

    private int  samples;
    private long sumActiveDp;
    private int  peakActiveDp;
    private long sumShipsAlive;
    private int  peakShipsAlive;
    private long sumFighters;
    private int  peakFighters;
    private long sumProjectiles;
    private int  peakProjectiles;
    private long sumMissiles;
    private int  peakMissiles;
    private long sumBeams;
    private int  peakBeams;
    private long sumWrecks;
    private int  peakWrecks;

    public void add(int activeDp, int shipsAlive, int fighters, int projectiles, int missiles, int beams, int wrecks) {
        samples++;
        sumActiveDp += activeDp;
        peakActiveDp = Math.max(peakActiveDp, activeDp);
        sumShipsAlive += shipsAlive;
        peakShipsAlive = Math.max(peakShipsAlive, shipsAlive);
        sumFighters += fighters;
        peakFighters = Math.max(peakFighters, fighters);
        sumProjectiles += projectiles;
        peakProjectiles = Math.max(peakProjectiles, projectiles);
        sumMissiles += missiles;
        peakMissiles = Math.max(peakMissiles, missiles);
        sumBeams += beams;
        peakBeams = Math.max(peakBeams, beams);
        sumWrecks += wrecks;
        peakWrecks = Math.max(peakWrecks, wrecks);
    }

    public BenchmarkReport.EntitySummary summarize() {
        if (samples == 0) {
            return new BenchmarkReport.EntitySummary(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        double n = samples;
        return new BenchmarkReport.EntitySummary(
                sumActiveDp / n, peakActiveDp,
                sumShipsAlive / n, peakShipsAlive,
                sumFighters / n, peakFighters,
                sumProjectiles / n, peakProjectiles,
                sumMissiles / n, peakMissiles,
                sumBeams / n, peakBeams,
                sumWrecks / n, peakWrecks);
    }

}
