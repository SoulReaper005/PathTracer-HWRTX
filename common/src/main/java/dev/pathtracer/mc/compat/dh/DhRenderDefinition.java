package dev.pathtracer.mc.compat.dh;

import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainRenderPass;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.*;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.*;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import com.seibel.distanthorizons.api.objects.render.IDebugBox;
import com.seibel.distanthorizons.api.objects.util.IDhApiReadOnlyList;
import dev.pathtracer.core.render.LodAccel;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * A renderer for Distant Horizons that draws nothing. It hands the terrain to the path tracer, which does its own
 * fog, occlusion, fading and antialiasing. Distant Horizons does not check for missing parts, so each is an empty one.
 */
final class DhRenderDefinition extends AbstractDhApiRenderDefinition {
	/** Distant Horizons splits each section into 64 by 64 columns. */
	private static final int SECTION_COLUMNS = 64;

	private final LodAccel lods;

	DhRenderDefinition(LodAccel lods) {
		this.lods = lods;
	}

	private void renderTerrain(EDhApiTerrainRenderPass pass, IDhApiReadOnlyList<? extends IDhApiTerrainBufferContainer> containers) {
		// Every pass gets the same list, and each section holds the quads of all passes.
		if (pass != EDhApiTerrainRenderPass.OPAQUE) return;
		List<LodAccel.Section> sections = new ArrayList<>(containers.size());
		for (int i = 0; i < containers.size(); i++) {
			IDhApiTerrainBufferContainer container = containers.get(i);
			if (container.getUniformContainer() instanceof SectionHolder holder) sections.add(holder.section(container));
		}
		lods.show(sections);
	}

	/** Distant Horizons keeps one of these per section, which makes it the place to remember ours. */
	private static final class SectionHolder implements IDhApiTerrainContainerUniformBufferWrapper {
		private LodAccel.Section section;

		LodAccel.Section section(IDhApiTerrainBufferContainer container) {
			if (section == null) {
				List<LodAccel.Mesh> meshes = new ArrayList<>();
				collect(container.getVboOpaqueWrappers(), meshes);
				collect(container.getVboWithoutSsaoWrappers(), meshes);
				collect(container.getVboTransparentWrappers(), meshes);
				var corner = container.getMinCornerBlockPos();
				section = new LodAccel.Section(corner.x, corner.y, corner.z, SECTION_COLUMNS << container.getDetailLevel(), meshes);
			}
			return section;
		}

		private static void collect(IDhApiVertexBufferWrapper[] buffers, List<LodAccel.Mesh> meshes) {
			for (var buffer : buffers) {
				if (!(buffer instanceof VertexBuffer vertices)) continue;
				meshes.add(vertices.solid);
				meshes.add(vertices.translucent);
			}
		}

		@Override
		public void tryUpload(IDhApiTerrainBufferContainer container) {}

		@Override
		public void close() {}
	}

	/** Has two meshes because Distant Horizons also puts some water into its opaque buffers. */
	private static final class VertexBuffer implements IDhApiVertexBufferWrapper {
		private final LodAccel.Mesh solid, translucent;
		private int vertexCount;

		VertexBuffer(LodAccel lods) {
			solid = lods.createMesh(false);
			translucent = lods.createMesh(true);
		}

		@Override
		public void uploadVertexBuffer(ByteBuffer vertices, int count) {
			vertexCount = count;
			DhQuads.upload(vertices, count, solid, translucent);
		}

		@Override
		public void uploadIndexBuffer(ByteBuffer indices, int count) {}

		@Override
		public int getVertexCount() {
			return vertexCount;
		}

		@Override
		public void close() {
			solid.release();
			translucent.release();
		}
	}

	private static final class BoxBuffer implements IDhApiGenericObjectVertexBufferContainer {
		private volatile EState state = EState.NEW;

		@Override
		public void uploadDataToGpu() {}

		@Override
		public void updateCpuSideVertexData(List<DhApiRenderableBox> boxes) {}

		@Override
		public EState getState() {
			return state;
		}

		@Override
		public void setState(EState state) {
			this.state = state;
		}

		@Override
		public void close() {}
	}

	private static final class NoMeta implements IDhApiMetaRenderer {
		@Override
		public void runRenderPassSetup(DhApiRenderParam param) {}

		@Override
		public void runRenderPassCleanup(DhApiRenderParam param) {}

		@Override
		public void copyToMcTexture(DhApiRenderParam param) {}

		@Override
		public void clearDhDepthAndColorTextures(DhApiRenderParam param) {}
	}

	private static final class NoWireframe implements IDhApiDebugWireframeRenderer {
		@Override
		public void beginRenderBatch(DhApiRenderParam param) {}

		@Override
		public void renderBox(IDebugBox box) {}

		@Override
		public void endRenderBatch(DhApiRenderParam param) {}
	}

	private static final class NoGeneric implements IDhApiGenericRenderer {
		@Override
		public void preRender(DhApiRenderParam param) {}

		@Override
		public void render(DhApiRenderParam param, IDhApiRenderableBoxGroup boxes) {}

		@Override
		public void postRender(DhApiRenderParam param) {}

		@Override
		public void close() {}
	}

	private static final class NoAtlas implements IDhApiBlockTextureAtlas {
		@Override
		public void writeToTexture(ByteBuffer pixels, int x, int y, int width, int height) {}

		@Override
		public void tryCreateOrResize(int width, int height) {}

		@Override
		public void beforeWriteToTexture() {}

		@Override
		public void afterWriteToTexture() {}
	}

	private final IDhApiMetaRenderer meta = new NoMeta();
	private final IDhApiDebugWireframeRenderer wireframe = new NoWireframe();
	private final IDhApiGenericRenderer generic = new NoGeneric();
	private final IDhApiBlockTextureAtlas atlas = new NoAtlas();

	@Override
	public String getName() {
		return "LuxelWave path tracer";
	}

	@Override
	public EDhApiDepthDirection getDepthDirection() {
		return EDhApiDepthDirection.REVERSE_Z;
	}

	@Override
	public EDhApiDepthRange getDepthRange() {
		return EDhApiDepthRange.ZERO_TO_POS_ONE;
	}

	@Override
	public EDhApiRenderingApi getRenderApi() {
		return EDhApiRenderingApi.VULKAN;
	}

	@Override
	public boolean isNativeRenderer() {
		return true;
	}

	@Override
	public EDhApiTerrainVertexFormat getTerrainVertexFormat() {
		return EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE;
	}

	@Override
	public IDhApiMetaRenderer getMetaRenderer() {
		return meta;
	}

	@Override
	public IDhApiTerrainRenderer getTerrainRenderer() {
		return (param, pass, containers) -> renderTerrain(pass, containers);
	}

	@Override
	public IDhApiSsaoRenderer getSsaoRenderer() {
		return param -> {};
	}

	@Override
	public IDhApiFogRenderer getFogRenderer() {
		return (param, fog) -> {};
	}

	@Override
	public IDhApiFarFadeRenderer getFarFadeRenderer() {
		return param -> {};
	}

	@Override
	public IDhApiAntiAliasRenderer getAntiAliasRenderer() {
		return param -> {};
	}

	@Override
	public IDhApiDebugWireframeRenderer getDebugWireframeRenderer() {
		return wireframe;
	}

	@Override
	public IDhApiVanillaFadeRenderer getVanillaFadeRenderer() {
		return param -> {};
	}

	@Override
	public IDhApiTestTriangleRenderer getTestTriangleRenderer() {
		return param -> {};
	}

	@Override
	public IDhApiGenericRenderer getGenericRenderer() {
		return generic;
	}

	@Override
	public IDhApiBlockTextureAtlas getTextureAtlasWrapper() {
		return atlas;
	}

	@Override
	public IDhApiVertexBufferWrapper createVboWrapper(String name) {
		return new VertexBuffer(lods);
	}

	@Override
	public IDhApiTerrainContainerUniformBufferWrapper createLodContainerUniformWrapper() {
		return new SectionHolder();
	}

	@Override
	public IDhApiGenericObjectVertexBufferContainer createGenericObjectVboContainer() {
		return new BoxBuffer();
	}
}
