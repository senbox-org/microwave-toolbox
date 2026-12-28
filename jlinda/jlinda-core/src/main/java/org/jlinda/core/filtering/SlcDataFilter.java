package org.jlinda.core.filtering;

import org.ejml.data.DMatrixRMaj;
import org.jlinda.core.SLCImage;
import org.jlinda.core.Window;
import org.jlinda.core.utils.complex.DComplexMatrix;

public abstract class SlcDataFilter implements DataFilter {

    /// fields ///
    DComplexMatrix data;

    DMatrixRMaj filter;
    SLCImage metadata;
    Window tile;

    public void defineFilter() throws Exception {
    }

    public void applyFilter() {
    }

    /// getters and setters ///
    public DComplexMatrix getData() {
        return data;
    }

    public void setData(DComplexMatrix data) {
        this.data = data;
    }

    public DMatrixRMaj getFilter() {
        return filter;
    }

    public void setFilter(DMatrixRMaj filter) {
        this.filter = filter;
    }

    public SLCImage getMetadata() {
        return metadata;
    }

    public void setMetadata(SLCImage metadata) {
        this.metadata = metadata;
    }

    public Window getTile() {
        return tile;
    }

    public void setTile(Window tile) {
        this.tile = tile;
    }

}
