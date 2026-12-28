package onetap.sender;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

/** What the web page says when something is wrong. */
@ControllerAdvice(assignableTypes = DemoPage.class)
public class PageErrors {

    @ExceptionHandler({ResourceAccessException.class, HttpServerErrorException.class})
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    @ResponseBody
    public String notRunning() {
        return "The posting service is not answering. Start it, then load this page again.";
    }

    @ExceptionHandler({HttpClientErrorException.NotFound.class, HttpClientErrorException.BadRequest.class})
    @ResponseStatus(HttpStatus.NOT_FOUND)
    @ResponseBody
    public String notFound() {
        return "That visit does not exist, or the posting service was started without the demo profile.";
    }
}
