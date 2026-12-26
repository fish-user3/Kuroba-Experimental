// Not a part of JS Paint: connects it to KurobaEx, see WebDrawingController
"use strict";
localStorage["jspaint language"] = "en";
localStorage["jspaint disable seasonal theme"] = "true";

const kurobaState = { exported: null };

function kurobaBlobToDataUrl(blob) {
	return new Promise((resolve, reject) => {
		const reader = new FileReader();
		reader.onload = () => resolve(reader.result);
		reader.onerror = () => reject(reader.error);
		reader.readAsDataURL(blob);
	});
}

// Called by the app
window.kurobaExport = () => {
	const exported = kurobaState.exported;
	kurobaState.exported = null;
	if (exported) {
		return exported;
	}
	// These are not in window, app-state.js declares them with "let" and app.js creates the canvas later
	if (typeof main_canvas === "undefined" || !main_canvas) {
		return "";
	}
	// Puts the selection and the text that is being written on the canvas
	window.kurobaDeselect?.();
	return main_canvas.toDataURL("image/png");
};
window.kurobaIsEmpty = () => typeof undos === "undefined" || undos.length === 0;

// "Save" attaches the drawing, there is nowhere else to save it to
window.systemHooks = {
	showSaveFileDialog: async ({ formats, getBlob, savedCallbackUnreliable }) => {
		const format = formats.find((f) => f.formatID === "image/png") ?? formats[0];
		const blob = await getBlob(format?.formatID);
		kurobaState.exported = await kurobaBlobToDataUrl(blob);
		savedCallbackUnreliable?.({ newFileName: "drawing", newFileFormatID: format?.formatID, newFileHandle: undefined, newBlob: blob });
		console.log("kuroba-drawing:attach");
	},
};
