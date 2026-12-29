package dev.pathtracer.mc.compat;

/** Implemented by Sodium's meshing task: scans the section as usual but builds no raster geometry. */
public interface GeometrySkippingTask {
	void pathtracer$skipGeometry();
}
