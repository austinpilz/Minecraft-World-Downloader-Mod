package com.pilzbros.archiver.survey;

/**
 * Result of visiting one warp. Stored as JSON, so fields may only be added.
 */
public class WarpRecord {
    public enum Status { VISITED, FAILED }

    public String warp;
    public Status status;
    public int attempts;
    /** What the server said if the warp failed, or a remark if it didn't go entirely as expected. */
    public String message;
    public String time;
    public double seconds;

    /** Null if the warp failed. */
    public SurveyLocation location;

    public boolean isVisited() {
        return status == Status.VISITED && location != null;
    }

    /** Horizontal distance to 0, 0. */
    double distanceToOrigin() {
        return Math.hypot(location.x(), location.z());
    }
}
